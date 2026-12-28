import SwiftUI

// MARK: - Glass mode environment (liquid glass / solid / follow system)

private struct BuluskyGlassModeKey: EnvironmentKey {
    static let defaultValue: BuluskyGlassMode = .liquidGlass
}

public extension EnvironmentValues {
    var buluskyGlassMode: BuluskyGlassMode {
        get { self[BuluskyGlassModeKey.self] }
        set { self[BuluskyGlassModeKey.self] = newValue }
    }
}

public extension View {
    func buluskyGlassMode(_ mode: BuluskyGlassMode) -> some View {
        environment(\.buluskyGlassMode, mode)
    }
}

/// One continuous whole-screen background: no panel segmentation, no dividers.
public struct BuluskyAmbientBackground: View {
    @Environment(\.colorScheme) private var colorScheme

    public init() {}

    public var body: some View {
        ZStack {
            BuluskyTheme.surface.ignoresSafeArea()
            RadialGradient(
                colors: [Color.cyan.opacity(colorScheme == .dark ? 0.16 : 0.10), Color.clear],
                center: .topLeading,
                startRadius: 20,
                endRadius: 560
            ).ignoresSafeArea()
            RadialGradient(
                colors: [Color.indigo.opacity(colorScheme == .dark ? 0.18 : 0.10), Color.clear],
                center: .bottomTrailing,
                startRadius: 20,
                endRadius: 580
            ).ignoresSafeArea()
        }
    }
}

/// Frameless native Liquid Glass (glassEffect on OS 26), real material blur on
/// earlier systems, solid fill in solid mode or when Reduce Transparency is on.
public struct BuluskyGlassCardModifier: ViewModifier {
    var cornerRadius: CGFloat
    var interactive: Bool = false

    @Environment(\.buluskyGlassMode) private var glassMode
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency

    public init(cornerRadius: CGFloat, interactive: Bool = false) {
        self.cornerRadius = cornerRadius
        self.interactive = interactive
    }

    private var useSolid: Bool {
        if reduceTransparency { return true }
        return glassMode == .solid
    }

    public func body(content: Content) -> some View {
        let shape = RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
        if useSolid {
            content.background(BuluskyTheme.card, in: shape)
        } else if #available(iOS 26.0, macOS 26.0, tvOS 26.0, *) {
            if interactive {
                content.glassEffect(.regular.interactive(), in: shape)
            } else {
                content.glassEffect(.regular, in: shape)
            }
        } else {
            content.background(.ultraThinMaterial, in: shape)
        }
    }
}

public struct BuluskyNativeGlassModifier: ViewModifier {
    var cornerRadius: CGFloat
    var interactive: Bool = false

    public init(cornerRadius: CGFloat, interactive: Bool = false) {
        self.cornerRadius = cornerRadius
        self.interactive = interactive
    }

    public func body(content: Content) -> some View {
        content.modifier(BuluskyGlassCardModifier(cornerRadius: cornerRadius, interactive: interactive))
    }
}

public struct BuluskyGlassButtonStyle: ButtonStyle {
    public init() {}
    public func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .modifier(BuluskyNativeGlassModifier(cornerRadius: 14, interactive: true))
            .scaleEffect(configuration.isPressed ? 0.96 : 1.0)
            .animation(.spring(response: 0.25, dampingFraction: 0.72), value: configuration.isPressed)
    }
}

public extension View {
    func buluskyGlassCard(cornerRadius: CGFloat = 18) -> some View {
        modifier(BuluskyGlassCardModifier(cornerRadius: cornerRadius))
    }
}
