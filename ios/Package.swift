// swift-tools-version: 5.9
import PackageDescription
let package = Package(
    name: "OpenSABProtocol",
    products: [.library(name: "OpenSABProtocol", targets: ["OpenSABProtocol"])],
    targets: [
        .target(name: "OpenSABProtocol", path: "Sources/Protocol"),
        .testTarget(name: "OpenSABProtocolTests", dependencies: ["OpenSABProtocol"], path: "Tests")
    ]
)
