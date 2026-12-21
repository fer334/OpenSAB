package com.opensab.sab.session.ble

data class GattInventorySnapshot(val services: List<GattServiceInfo>, val negotiatedMtu: Int)

data class GattServiceInfo(
    val uuid: String,
    val instanceId: Int,
    val type: Int,
    val includedServiceUuids: List<String>,
    val characteristics: List<GattCharacteristicInfo>
)

data class GattCharacteristicInfo(
    val uuid: String,
    val instanceId: Int,
    val properties: Int,
    val permissions: Int,
    val descriptors: List<String>
)
