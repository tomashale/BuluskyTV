import SwiftUI

public struct BuluskyAmbientBackground: View {
    public init() {}
    public var body: some View {
        ZStack {
            Color(red: 0.04, green: 0.05, blue: 0.08).ignoresSafeArea()
            RadialGradient(
                colors: [Color.cyan.opacity(0.16), Color.clear],
                center: .topLeading,
                startRadius: 20,
                endRadius: 520
            ).ignoresSafeArea()
            RadialGradient(
                colors: [Color.indigo.opacity(0.18), Color.clear],
                center: .bottomTrailing,
                startRadius: 20,
                endRadius: 540
            ).ignoresSafeArea()
        }
    }
}

public struct BuluskyGlassCardModifier: ViewModifier {
    var cornerRadius: CGFloat

    public init(cornerRadius: CGFloat) {
        self.cornerRadius = cornerRadius
    }

    public func body(content: Content) -> some View {
        if #available(iOS 26.0, macOS 26.0, tvOS 26.0, *) {
            content
                .glassEffect(.regular, in: RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
        } else {
            content
                .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                        .stroke(
                            LinearGradient(
                                colors: [Color.white.opacity(0.32), Color.white.opacity(0.06)],
                                startPoint: .topLeading,
                                endPoint: .bottomTrailing
                            ),
                            lineWidth: 1
                        )
                )
                .shadow(color: Color.black.opacity(0.28), radius: 12, x: 0, y: 6)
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
        if #available(iOS 26.0, macOS 26.0, tvOS 26.0, *) {
            if interactive {
                content.glassEffect(.regular.interactive(), in: RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
            } else {
                content.glassEffect(.regular, in: RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
            }
        } else {
            content.background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
        }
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
