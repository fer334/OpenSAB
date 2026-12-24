# OpenSAB iOS: plan de implementación, IPA y contribución

**Objetivo:** entregar en el fork `fer334/OpenSAB` un IPA de iOS generado por GitHub Actions y descargable desde Releases, con la experiencia del OpenSAB original en todo lo que permitan iOS y el tablero. Primera referencia de hardware: iPhone 13 Pro Max con iOS 18 y Honda CB650R 2025 con TFT. Confirmar versión de iOS y modelo de tablero al probar. No contar como paridad un botón que solo aparece en la UI.

**Punto de partida:** [el prototipo existente](https://github.com/fer334/OpenSAB/tree/ios/ble-discovery) descubre anuncios Bluetooth y muestra una demo. No conecta al TFT, no envía contenido y no tiene IPA verificado. Conservarlo como referencia. Medir contra un SHA concreto del [OpenSAB original](https://github.com/subenoeva/OpenSAB), no contra un `main` cambiante.

## Fase 1 · Probar primero que iPhone y TFT pueden interoperar

- Mantener el cliente SwiftUI separado del Android en `ios/`. Aislar transporte Bluetooth, sesión, eventos del mando y presentación del tablero detrás de interfaces que acepten un simulador con datos sintéticos.
- Implementar conexión y reconexión solo por el flujo de emparejamiento y las interfaces documentadas y autorizadas. No tocar firmware ni intentar eludir el emparejamiento. Si no hay una vía autorizada para la sesión, parar esa parte y documentar el bloqueo; no presentar la demo como equivalente.
- Elegir una primera prueba física: conexión y desconexión con la moto estacionada, una indicación no crítica en el área que admite el TFT y un evento del mando. Luego probar pantalla bloqueada, pérdida de Bluetooth, reinicio del tablero y recuperación. [Core Bluetooth en segundo plano](https://developer.apple.com/library/archive/documentation/NetworkingInternetWeb/Conceptual/CoreBluetooth_concepts/CoreBluetoothBackgroundProcessingForIOSApps/PerformingTasksWhileYourAppIsInTheBackground.html) no equivale a ejecución continua.

## Fase 2 · Portar y medir paridad por funcionalidad

| Original | Objetivo iOS y criterio de aceptación |
| --- | --- |
| TFT y mando | Reproducir las pantallas y acciones que el tablero acepte; limpiar estado al desconectar y no controlar funciones de la moto. Verificar primero TFT de color; LCD de segmentos y otros modelos quedan sin confirmar hasta probarlos. |
| Navegación | Indicaciones y distancia en TFT. Probar rutas de la propia app con [MapKit](https://developer.apple.com/documentation/mapkit/mkdirections); validar progresión, desvío y cancelación. El original muestra giros, no un mapa completo. No asumir que iOS permite leer el giro activo de Google Maps, Organic Maps o CoMaps de otra app. |
| Música y casco | Título, reproducir/pausar y cambiar pista para un reproductor soportado; verificar por separado volumen, casco conectado y bloqueo de pantalla. Evaluar [MediaPlayer](https://developer.apple.com/documentation/mediaplayer/mpmusicplayercontroller) y APIs oficiales por proveedor. No prometer control universal de apps. |
| Llamadas y mensajes | Probar qué expone iOS y qué ya gestiona el perfil Bluetooth del vehículo. No asumir acceso a llamadas del sistema ni a notificaciones o respuestas de WhatsApp, Telegram, Signal y SMS de otras apps. Si no hay API pública, marcar no disponible; un [compositor de SMS](https://developer.apple.com/documentation/messageui/mfmessagecomposeviewcontroller) requiere intervención del usuario. |
| Registro de rutas | Guardado local con permisos explícitos; rutas, mapa, resumen y exportaciones GPX/GeoJSON/CSV. Validar una ruta simulada y recuperación tras interrupción. Agregar elevación, curvas, repetición, tarjetas y zonas de privacidad por separado; validar que la exportación oculta lo que debe ocultar. |
| Clima, webhooks e IA | Clima opcional con ubicación aproximada; webhooks desactivados de inicio, URL HTTPS, credenciales en Keychain y confirmación explícita para disparar. IA local opcional: probar licencia, memoria, descarga y funcionamiento sin conexión. No pasar datos personales en tests o CI. |
| Emergencias y actualizaciones | La demo no envía alertas ni SMS. No anunciar equivalencia de eCall ni usarla como sistema de seguridad; requerir validación independiente y una vía de iOS admitida antes de plantear esa función. Cambiar el autoactualizador APK por el enlace a Releases para pruebas. |

Usar estados **verificada / alternativa iOS / bloqueada / sin probar** en el README. En cada caso contrastar con la misma operación en Android; documentar el resultado por dispositivo y no esconder diferencias. Si el camino hacia la sesión BLE se bloquea, presentar esa decisión antes de invertir en el resto del port.

## Fase 3 · GitHub Actions que entrega un IPA, no solo un simulador

1. **Pruebas:** runner macOS con versión de Xcode identificada y dependencias fijadas; compilar y ejecutar pruebas en simulador para UI, permisos, conexión simulada, navegación y registro. No usar secretos de firma en PRs. Verificar que los tests existentes de Android no se vean afectados.
2. **Dispositivo:** job distinto para `generic/platform=iOS`, Release, arm64, destino mínimo iOS 18. Generar el paquete con `Payload/OpenSAB.app`, verificar que el ZIP abre, que el ejecutable es de iPhone y que el `Info.plist` trae nombre, identificador, versión y permiso Bluetooth. Publicar el artefacto y un checksum; si falla algún paso, no publicar release.
3. **Distribución de prueba:** por defecto, `OpenSAB-iOS-unsigned.ipa` para que Fer lo firme con Feather, como con Mural. No es instalable directamente. El plan alternativo es un IPA firmado con [Xcode para dispositivos registrados](https://developer.apple.com/documentation/xcode/distributing-apps-to-your-development-devices) si Fer prefiere aportar una identidad y un perfil de firma mediante un flujo seguro; no guardar credenciales en el repo ni pasarlas por chat.
4. **Arranque en el fork:** habilitar Actions y verificar que el primer push se hace con credenciales autorizadas que sí disparen workflows. Usar un evento `push` filtrado para la rama de entrega y una release de prueba identificada por SHA; solo el job de publicación necesita `contents: write`. No depender solo de `workflow_dispatch` mientras el workflow no esté en la rama por defecto, según [GitHub Docs](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/manually-run-a-workflow). Si Actions está deshabilitado o no se dispara, diagnosticarlo antes de prometer un link; no modificar `main` como atajo.
5. **Aceptación del IPA:** run verde, link de Release y paquete comprobado; Fer confirma que Feather muestra el nombre, instala y abre. Marcar aparte qué se probó en su iPhone y su TFT. Un run verde no valida BLE real.

## Fase 4 · Un solo commit y contribución después

- Trabajar en el cloud sin publicar cambios durante el desarrollo. Partir de `main` del fork, integrar el prototipo, código iOS, tests, documentación y workflow en una rama nueva. Mantener intacta la rama del prototipo. Preparar el diff entero y comprobar alcance, ausencia de secretos, permisos mínimos y pruebas disponibles.
- **Punto de espera:** cuando ese diff esté listo, avisarle a Fer qué pasó, qué falta validar y qué archivos incluye. Esperar su OK **antes de crear el commit**. Después crear un único commit en la rama nueva y publicarlo de una sola vez si hay acceso a Git por el cloud. Con el conector de GitHub puede seguir habiendo varias aprobaciones aunque el historial tenga un solo commit.
- Si una prueba posterior exige corregir el código, no reescribir ni forzar la rama publicada sin acordarlo. Mantener `main` intacta y resolver la siguiente publicación con Fer.
- Tras la prueba en hardware y con permiso explícito, proponer el soporte iOS en un issue del proyecto original, como pide su [guía de contribución](https://github.com/subenoeva/OpenSAB/blob/main/CONTRIBUTING.md). Acordar si prefieren incluir iOS o mantenerlo como companion. Adjuntar matriz de paridad, demo y pruebas sin datos personales. Preparar el PR upstream con el alcance aceptado, conservar créditos y licencia, correr `./gradlew unitTests` y no llevar el workflow del fork al PR si el mantenedor no lo acuerda. No publicar el issue ni el PR todavía.

**Criterio de entrega:** un commit nuevo en una rama de prueba, IPA en Releases y un informe honesto de paridad. El objetivo es maximizar la equivalencia, no declarar como idénticas las funciones que iOS no expone.


## Actual 0.3 migration status

The fork-only [feature matrix](README.md) supersedes the initial discovery-only status. Code for normal, opt-in SAB session negotiation and strict acknowledged display cards is experimental. The original Android source and signing workflow are unchanged. Neither a green simulator build nor an IPA package proves Honda hardware parity. Obtain parked test results and ask the upstream maintainer before opening a contribution; do not claim iOS feature parity in upstream release notes.

## Parity iteration 0.4

See the current iOS matrix in README.md. This iteration consolidates session/TFT, navigation, rides, media/communications and the Android-compatible local Assist model plus weather/garage/update alternatives. iOS platform restrictions are not represented as successful parity. Keep one feature-complete test commit in the fork, verify simulator and phone package before distributing, record separate physical results, and agree on upstream scope with the maintainer only after obtaining the rider's approval.
