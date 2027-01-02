import SwiftUI

// MARK: - Glass mode environment (liquid glass / solid / follow system)

private struct BuluskyGlassModeKey: EnvironmentKey {
    static let defaultValue: BuluskyGlassMode = .liquidGlass
}

private struct BuluskyGlassIntensityKey: EnvironmentKey {
    static let defaultValue: Double = 0.5
}

public extension EnvironmentValues {
    var buluskyGlassMode: BuluskyGlassMode {
        get { self[BuluskyGlassModeKey.self] }
        set { self[BuluskyGlassModeKey.self] = newValue }
    }
    var buluskyGlassIntensity: Double {
        get { self[BuluskyGlassIntensityKey.self] }
        set { self[BuluskyGlassIntensityKey.self] = newValue }
    }
}

public extension View {
    /// focusSection() exists only on tvOS; shared screens call this so
    /// iPhone/iPad/macOS compile and behave as a no-op.
    @ViewBuilder
    func buluskyFocusSection() -> some View {
        #if os(tvOS)
        self.focusSection()
        #else
        self
        #endif
    }

    /// tvOS only: remove a subtree from the remote focus chain (video
    /// surfaces, visual-only HUDs, content under the splash). Other
    /// platforms keep keyboard/touch focus untouched. Deployment targets
    /// (iOS 17 / macOS 14 / tvOS 17) all provide focusable(_:interactions:).
    @ViewBuilder
    func buluskyTvFocusable(_ enabled: Bool) -> some View {
        #if os(tvOS)
        self.focusable(enabled)
        #else
        self
        #endif
    }
}

/// Button style with no idle/pressed/focused decoration at all. Required
/// for the invisible fullscreen focus catcher: PlainButtonStyle may paint
/// a system focus platter sized to the button, which would cover the
/// whole video when the catcher is full-screen.
public struct BuluskyNoFocusEffectButtonStyle: ButtonStyle {
    public init() {}
    public func makeBody(configuration: Configuration) -> some View {
        configuration.label
    }
}

public extension View {
    func buluskyGlassMode(_ mode: BuluskyGlassMode) -> some View {
        environment(\.buluskyGlassMode, mode)
    }
    func buluskyGlassIntensity(_ value: Double) -> some View {
        environment(\.buluskyGlassIntensity, value)
    }
}

/// Bare chip (Android v20 top-bar parity): unfocused it is text only with
/// no dark tray; the selected page keeps a light accent hint; true remote
/// focus gets the strong accent highlight. Exactly one strong highlight
/// exists at a time because it follows the focus engine.
public struct BuluskyBareChip: ViewModifier {
    var selected: Bool = false
    var horizontal: CGFloat = 16
    var vertical: CGFloat = 10
    @Environment(\.isFocused) private var isFocused

    public init(selected: Bool = false, horizontal: CGFloat = 16, vertical: CGFloat = 10) {
        self.selected = selected
        self.horizontal = horizontal
        self.vertical = vertical
    }

    public func body(content: Content) -> some View {
        content
            .padding(.horizontal, horizontal)
            .padding(.vertical, vertical)
            .background(
                isFocused
                    ? BuluskyTheme.accent
                    : (selected ? BuluskyTheme.accent.opacity(0.22) : Color.clear),
                in: Capsule()
            )
            .foregroundStyle(
                isFocused ? Color.black : (selected ? BuluskyTheme.accent : Color.primary)
            )
            .scaleEffect(isFocused ? 1.05 : 1.0)
            .brightness(isFocused ? 0.08 : 0)
            .animation(.easeInOut(duration: 0.15), value: isFocused)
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
    @Environment(\.buluskyGlassIntensity) private var glassIntensity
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
            // Real background-sampled glassEffect; intensity only tints it.
            let glass = Glass.regular.tint(
                BuluskyTheme.accent.opacity(glassIntensity * 0.18)
            )
            if interactive {
                content.glassEffect(glass.interactive(), in: shape)
            } else {
                content.glassEffect(glass, in: shape)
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

/// TV remote focus, unmistakable at distance without shadow or border:
/// scale up, brighten, and deepen the glass tint behind the content.
/// Apply inside the button label so \.isFocused reflects that button.
public struct BuluskyTvFocusModifier: ViewModifier {
    var cornerRadius: CGFloat = 20
    var scale: CGFloat = 1.06
    var enabled: Bool = true
    @Environment(\.isFocused) private var isFocused
    public init(cornerRadius: CGFloat = 20, scale: CGFloat = 1.06, enabled: Bool = true) {
        self.cornerRadius = cornerRadius
        self.scale = scale
        self.enabled = enabled
    }
    public func body(content: Content) -> some View {
        content
            .background(
                (enabled && isFocused) ? BuluskyTheme.accent.opacity(0.20) : Color.clear,
                in: RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
            )
            .scaleEffect(enabled && isFocused ? scale : 1.0)
            .brightness(enabled && isFocused ? 0.12 : 0)
            .animation(.easeInOut(duration: 0.18), value: isFocused)
    }
}

public extension View {
    func buluskyTvFocus(cornerRadius: CGFloat = 20, scale: CGFloat = 1.06, enabled: Bool = true) -> some View {
        modifier(BuluskyTvFocusModifier(cornerRadius: cornerRadius, scale: scale, enabled: enabled))
    }
}

public struct BuluskyGlassButtonStyle: ButtonStyle {
    public init() {}
    public func makeBody(configuration: Configuration) -> some View {
        BuluskyGlassButtonBody(configuration: configuration)
    }
}

private struct BuluskyGlassButtonBody: View {
    let configuration: ButtonStyleConfiguration
    @Environment(\.isFocused) private var isFocused
    var body: some View {
        configuration.label
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .modifier(BuluskyNativeGlassModifier(cornerRadius: 14, interactive: true))
            .background(
                isFocused ? BuluskyTheme.accent.opacity(0.20) : Color.clear,
                in: RoundedRectangle(cornerRadius: 14, style: .continuous)
            )
            .scaleEffect(configuration.isPressed ? 0.96 : (isFocused ? 1.05 : 1.0))
            .brightness(isFocused ? 0.10 : 0)
            .animation(.spring(response: 0.25, dampingFraction: 0.72), value: configuration.isPressed)
            .animation(.easeInOut(duration: 0.15), value: isFocused)
    }
}

public extension View {
    func buluskyGlassCard(cornerRadius: CGFloat = 18) -> some View {
        modifier(BuluskyGlassCardModifier(cornerRadius: cornerRadius))
    }
}
