// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "WeaveMac",
    platforms: [.macOS(.v14)],
    products: [
        .executable(name: "WeaveMac", targets: ["WeaveMac"]),
        .executable(name: "WeaveCoreServiceHost", targets: ["WeaveCoreServiceHost"]),
    ],
    dependencies: [
        .package(url: "https://github.com/jpsim/Yams.git", exact: "6.2.2"),
    ],
    targets: [
        .target(name: "WeaveCoreRuntime", dependencies: ["WeaveCoreBroker", "WeaveImport", .product(name: "Yams", package: "Yams")]),
        .target(name: "WeaveCoreBroker", linkerSettings: [.linkedFramework("Security")]),
        .testTarget(name: "WeaveCoreBrokerTests", dependencies: ["WeaveCoreBroker"]),
        .target(name: "WeaveCoreService", dependencies: ["WeaveCoreBroker", "WeaveCoreRuntime"]),
        .executableTarget(name: "WeaveCoreServiceHost", dependencies: ["WeaveCoreService"]),
        .testTarget(name: "WeaveCoreServiceTests", dependencies: ["WeaveCoreService", "WeaveCoreBroker", "WeaveCoreRuntime"]),
        .executableTarget(name: "WeaveCoreLifecycleProbe", dependencies: ["WeaveCoreService", "WeaveCoreBroker"], path: "Tests/Fixtures/CoreLifecycleProbe"),
        // Stands in for the app in test-tun-acceptance.sh; never packaged.
        .executableTarget(name: "WeaveServiceProbe", dependencies: ["WeaveCoreBroker"], path: "Tests/Fixtures/ServiceProbe"),
        // Turns share links and other clients' configurations into core nodes; Foundation only.
        .target(name: "WeaveImport"),
        .testTarget(name: "WeaveImportTests", dependencies: ["WeaveImport"], resources: [.copy("Fixtures")]),
        .target(name: "CWeaveHTTP", linkerSettings: [.linkedLibrary("curl")]),
        .executableTarget(
            name: "WeaveMac",
            dependencies: ["CWeaveHTTP", "WeaveCoreRuntime", "WeaveCoreBroker", "WeaveImport"],
            path: "Sources/WeaveMac",
            swiftSettings: [
                .unsafeFlags(["-Xfrontend", "-strict-concurrency=minimal"]),
            ],
            linkerSettings: [
                .linkedFramework("SwiftUI"),
                .linkedFramework("AppKit"),
                .linkedFramework("CryptoKit"),
                .linkedFramework("Network"),
                .linkedFramework("Security"),
                .linkedFramework("CoreImage"),
                .linkedFramework("Vision"),
                .linkedFramework("LocalAuthentication"),
                .linkedFramework("ServiceManagement"),
            ],
        ),
        .testTarget(name: "WeaveMacTests", dependencies: ["WeaveMac", "WeaveImport", "WeaveCoreRuntime", "WeaveCoreBroker", "WeaveCoreService", .product(name: "Yams", package: "Yams")]),
    ],
)
