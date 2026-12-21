package com.opensab.app.source.garage

import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageHttpMethod
import com.opensab.domain.garage.GarageTriggerResult
import com.opensab.domain.garage.GarageWebhookClient
import com.opensab.logging.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * [GarageWebhookClient] backed by OkHttp.
 *
 * Allows `https` to any host but cleartext `http` only to local-network hosts (loopback, private
 * and link-local ranges, `.local`/`.lan`/`.home`/`.internal`/`.home.arpa` names and single-label
 * names). Cleartext routes use direct connections and require every resolved address to be local.
 * Redirects are disabled for both schemes.
 * Attaches optional `Authorization: Bearer <token>` headers without ever logging the token,
 * cancels the in-flight HTTP call if the caller coroutine is cancelled, and enforces bounded
 * timeouts so a stalled LAN endpoint never hangs the session scope.
 */
class OkHttpGarageWebhookClient(
    client: OkHttpClient = defaultClient(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : GarageWebhookClient {

    private val client: OkHttpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val cleartextClient: OkHttpClient = this.client.newBuilder()
        .proxy(Proxy.NO_PROXY)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val localAddresses = client.dns.lookup(hostname).filter(::isLocalNetworkAddress)
                if (localAddresses.isEmpty()) {
                    throw UnknownHostException("Cleartext HTTP requires local network addresses")
                }
                return localAddresses
            }
        })
        .build()

    override suspend fun trigger(action: GarageAction, bearerToken: String?): GarageTriggerResult =
        withContext(ioDispatcher) {
            val parsedUrl = action.url.trim().toHttpUrlOrNull()
            if (parsedUrl == null || parsedUrl.scheme !in ALLOWED_SCHEMES) {
                return@withContext GarageTriggerResult.Failure("Invalid URL")
            }
            if (parsedUrl.scheme == "http" && !isLocalNetworkHost(parsedUrl.host)) {
                Log.w("Garage action id=%s refused: cleartext HTTP to a non-local host", action.id)
                return@withContext GarageTriggerResult.Failure(
                    "Cleartext HTTP is only allowed for local network hosts"
                )
            }

            val builder = Request.Builder().url(parsedUrl)
            val token = bearerToken?.trim().orEmpty()
            if (token.isNotEmpty()) {
                if (!isValidHeaderToken(token)) {
                    Log.w("Garage action id=%s has invalid bearer token characters", action.id)
                    return@withContext GarageTriggerResult.Failure("Invalid bearer token")
                }
                try {
                    builder.header("Authorization", "Bearer $token")
                } catch (_: IllegalArgumentException) {
                    Log.w("Garage action id=%s rejected bearer token header", action.id)
                    return@withContext GarageTriggerResult.Failure("Invalid bearer token")
                }
            }

            when (action.method) {
                GarageHttpMethod.GET -> builder.get()
                GarageHttpMethod.POST -> {
                    val payload = action.body?.trim().orEmpty()
                    builder.post(payload.toRequestBody(JSON_MEDIA_TYPE))
                }
            }

            val requestClient = if (parsedUrl.scheme == "http") cleartextClient else client
            val call = requestClient.newCall(builder.build())
            suspendCancellableCoroutine<GarageTriggerResult> { cont ->
                cont.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onResponse(call: Call, response: Response) {
                        val result = response.use { res ->
                            val code = res.code
                            if (res.isSuccessful) {
                                Log.i("Triggered garage action id=%s -> HTTP %d", action.id, code)
                                GarageTriggerResult.Success(code)
                            } else {
                                Log.w("Garage action id=%s returned HTTP %d", action.id, code)
                                GarageTriggerResult.Failure("HTTP $code", httpCode = code)
                            }
                        }
                        if (cont.isActive) cont.resume(result)
                    }

                    override fun onFailure(call: Call, e: IOException) {
                        if (!cont.isActive || call.isCanceled()) return
                        Log.w("Garage action id=%s failed: %s", action.id, e.javaClass.simpleName)
                        cont.resume(GarageTriggerResult.Failure(e.message ?: e.javaClass.simpleName))
                    }
                })
            }
        }

    companion object {
        private val ALLOWED_SCHEMES = setOf("http", "https")
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private val LOCAL_NAME_SUFFIXES = listOf(".local", ".lan", ".home", ".internal", ".home.arpa")
        private val IPV4_LITERAL = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

        /**
         * True for hosts that stay inside the rider's network: loopback, RFC 1918, link-local and
         * IPv6 unique-local literals, `localhost`, single-label names and the usual LAN suffixes.
         * [host] is OkHttp's canonical form (lowercase, IPv6 without brackets); IP literals are
         * parsed without any DNS lookup.
         */
        internal fun isLocalNetworkHost(host: String): Boolean {
            val name = host.lowercase().trimEnd('.')
            if (name.isEmpty()) return false
            if (':' in name || IPV4_LITERAL.matches(name)) return isLocalAddressLiteral(name)
            if (name == "localhost" || '.' !in name) return true
            return LOCAL_NAME_SUFFIXES.any { name.endsWith(it) }
        }

        private fun isLocalAddressLiteral(literal: String): Boolean {
            val address = try {
                InetAddress.getByName(literal)
            } catch (_: UnknownHostException) {
                return false
            }
            return isLocalNetworkAddress(address)
        }

        internal fun isLocalNetworkAddress(address: InetAddress): Boolean =
            address.isLoopbackAddress || address.isLinkLocalAddress ||
                when (address) {
                    is Inet4Address -> address.isSiteLocalAddress
                    is Inet6Address -> (address.address[0].toInt() and 0xFE) == 0xFC
                    else -> false
                }

        private fun isValidHeaderToken(token: String): Boolean =
            token.all { ch -> ch in '\u0020'..'\u007E' }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}
