# OpenSAB para iOS: plan de contribución

## 1. Probar el prototipo en el fork
- Mantener `main` sincronizada con `subenoeva/OpenSAB`; trabajo aislado en una rama como `ios/ble-discovery`.
- Primera entrega: SwiftUI, descubrimiento BLE de la familia compatible, estados claros de permiso/Bluetooth y modo demo. Sin conexión activa o proyección TFT en este corte; no equivale a RoadSync.
- Abrir en Xcode y compilar para simulador / dispositivo. La demo prueba la UI, no el Bluetooth. En un iPhone y una CB650R 2025 estacionada, comprobar detección, ausencia de duplicados, Bluetooth apagado/permiso denegado, y encendido/apagado del tablero. Registrar modelo, iOS, resultado y límites sin identificadores Bluetooth ni datos personales.

## 2. Proponer el alcance antes de abrir un PR
- Cuando Fer dé el OK, abrir primero un issue corto porque es una plataforma nueva, tal como pide [CONTRIBUTING.md](https://github.com/subenoeva/OpenSAB/blob/main/CONTRIBUTING.md). Preguntar si prefieren `ios/` en el mismo repo o un companion separado. No publicar el issue ni el PR todavía.
- Mostrar una demo breve, resumen de la prueba en hardware y matriz de lo que funciona / está pendiente. Proponer un primer PR chico sin tocar Android ni `.github/workflows`; cualquier CI experimental queda en el fork hasta acordarlo. Preservar créditos y licencia del repositorio.

## 3. Enviar un PR pequeño y sumar funciones después
- En el primer PR: proyecto iOS, guía reproducible, estados de permiso y pruebas. Ejecutar las pruebas iOS y `./gradlew unitTests` antes de enviarlo; separar resultados de simulador y de iPhone físico. Aclarar qué hardware se verificó.
- En PRs posteriores, evaluar una sesión interoperable con las interfaces documentadas del tablero y validar una sola función visible con la moto estacionada. Ampliar modelo por modelo. No prometer el mapa completo: el README original describe indicaciones de giro en el TFT, no un mapa entero.
- Música, navegación y notificaciones requieren validación separada con las APIs que iOS expone. Dejar fuera de la primera versión firmware, funciones de emergencia, webhooks y paridad completa de Android.

**Criterio antes de contribuir:** build iOS reproducible, demo sin falsos positivos, prueba en un iPhone real documentada y acuerdo del mantenedor sobre el alcance.
