// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "BuluskyTVApple",
    platforms: [
        .iOS(.v17),
        .macOS(.v14),
        .tvOS(.v17)
    ],
    products: [
        .library(name: "BuluskyCore", targets: ["BuluskyCore"]),
        .library(name: "BuluskyAppleShared", targets: ["BuluskyAppleShared"])
    ],
    targets: [
        .target(
            name: "BuluskyCore",
            path: "Sources/BuluskyCore"
        ),
        .target(
            name: "BuluskyAppleShared",
            dependencies: ["BuluskyCore"],
            path: "Sources/BuluskyAppleShared"
        )
    ]
)
