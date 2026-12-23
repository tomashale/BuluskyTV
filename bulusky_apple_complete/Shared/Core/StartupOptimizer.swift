import Foundation

/// Bulusky TV 极致秒开调度器（Apple 端）
public final class StartupOptimizer {
    public static let shared = StartupOptimizer()
    private var appStartTime: CFAbsoluteTime = CFAbsoluteTimeGetCurrent()
    private var firstFrameReported = false

    private init() {}

    public func markAppStart() {
        appStartTime = CFAbsoluteTimeGetCurrent()
        firstFrameReported = false
    }

    public func markFirstFrameDrawn(screenName: String) {
        guard !firstFrameReported else { return }
        firstFrameReported = true
        let costMs = Int((CFAbsoluteTimeGetCurrent() - appStartTime) * 1000)
        print("[BuluskyStartup] TTID [\(screenName)] 首帧显示耗时: \(costMs)ms")
    }

    public func runOffMainAfterFirstFrame(delaySeconds: Double = 0.0, taskName: String, _ block: @escaping () -> Void) {
        DispatchQueue.global(qos: .utility).asyncAfter(deadline: .now() + delaySeconds) {
            let t0 = CFAbsoluteTimeGetCurrent()
            block()
            let costMs = Int((CFAbsoluteTimeGetCurrent() - t0) * 1000)
            print("[BuluskyStartup] 后台任务完成 [\(taskName)]: \(costMs)ms")
        }
    }
}
