import CoreGraphics

public enum BuluskyAdaptiveSpec {
    /// 判断是否处于 iPhone Duo 展开态或宽比例双屏模式
    public static func isDuoOrWideFold(size: CGSize) -> Bool {
        guard size.height > 0 else { return false }
        let ratio = size.width / size.height
        return size.width >= 580 && ratio >= 0.8 && ratio <= 2.1
    }
}
