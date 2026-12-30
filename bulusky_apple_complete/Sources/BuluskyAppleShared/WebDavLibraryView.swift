import SwiftUI
import BuluskyCore

/// Legacy entry point kept for existing links: WebDAV is now one of the
/// eight mount kinds in the unified mount manager (single icon-switched
/// form), and its library lives in the shared 影视库 wall with cache-first
/// incremental scanning.
public struct WebDavLibraryView: View {
    @ObservedObject var state: BuluskyAppState
    var formFactor: BuluskyFormFactor = .phone

    public init(state: BuluskyAppState, formFactor: BuluskyFormFactor = .phone) {
        self.state = state
        self.formFactor = formFactor
    }

    public var body: some View {
        BuluskyMountManagerView(state: state, formFactor: formFactor)
    }
}

public enum WebDavSibling {
    public static func posterUrl(for videoUrl: String) -> String {
        replacingExtension(videoUrl, with: "jpg")
    }

    public static func nfoUrl(for videoUrl: String) -> String {
        replacingExtension(videoUrl, with: "nfo")
    }

    private static func replacingExtension(_ url: String, with ext: String) -> String {
        guard let dot = url.lastIndex(of: "."),
              let slash = url.lastIndex(of: "/"), dot > slash else {
            return url + "." + ext
        }
        return String(url[..<dot]) + "." + ext
    }
}

