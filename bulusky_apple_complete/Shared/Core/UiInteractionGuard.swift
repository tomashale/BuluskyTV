import Foundation

/// 全局交互防连点与节流守卫（默认 350ms）
public final class UiInteractionGuard {
    public static let shared = UiInteractionGuard()
    private var lastClickTime: CFAbsoluteTime = 0
    private var lastKey: String = ""

    private init() {}

    public func canTrigger(key: String = "global", intervalSeconds: Double = 0.35) -> Bool {
        let now = CFAbsoluteTimeGetCurrent()
        if key == lastKey && (now - lastClickTime) < intervalSeconds {
            return false
        }
        lastKey = key
        lastClickTime = now
        return true
    }
}
