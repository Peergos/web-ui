import Network
import SwiftUI
import WebKit

@main
struct PeergosApp: App {
    static let name = "Peergos"
    static let port = ProcessInfo.processInfo.environment["PEERGOS_PORT"] ?? "7777";
    // the server's url carries a single use code the page swaps for the local api token
    static let url = ProcessInfo.processInfo.environment["PEERGOS_URL"] ?? "http://localhost:\(port)";

    @NSApplicationDelegateAdaptor private var appDelegate: AppDelegate

    var body: some Scene {
        WindowGroup(Self.name) {
            PeergosWebView()
        }.defaultSize(width: 1280, height: 900)
    }
}

class AppDelegate: NSObject, NSApplicationDelegate {
    func applicationDidFinishLaunching(_ notification: Notification) {
        let app = NSApplication.shared;
        app.setActivationPolicy(.regular)
        app.activate()
    }
}

struct PeergosWebView: NSViewRepresentable {
    func makeCoordinator() -> Coordinator {
        Coordinator()
    }

    func makeNSView(context: Context) -> WKWebView  {
        let config = WKWebViewConfiguration()
        // CSP does not cover WebRTC, so a sandboxed app could send what it can read
        // to any host. WebKit has no public switch: this private preference takes
        // RTCPeerConnection out of every frame, about:blank and srcdoc included.
        // KVC finds the setter as _setPeerConnectionEnabled:, hence the check.
        if config.preferences.responds(to: Selector(("_setPeerConnectionEnabled:"))) {
            config.preferences.setValue(false, forKey: "peerConnectionEnabled")
        } else {
            print("Warning: could not disable WebRTC, sandboxed apps can reach the network through it")
        }
        // CSP does not cover DNS prefetch or preconnect either, and either can carry
        // data out in a hostname. Everything but the local server goes to a proxy
        // that does not exist, so no remote name is ever resolved here: the proxy
        // would do that, and WebKit skips DNS prefetching when a proxy is set.
        // Payment and links out open in the browser, so nothing here needs more.
        if #available(macOS 14.0, *) {
            var nowhere = ProxyConfiguration(httpCONNECTProxy: .hostPort(host: "nowhere.invalid", port: 9))
            nowhere.allowFailover = false
            nowhere.excludedDomains = ["localhost", "*.localhost"]
            config.websiteDataStore.proxyConfigurations = [nowhere]
        } else {
            print("Warning: macOS 13 or older, sandboxed apps can leak data through DNS prefetch")
        }
        let webView = WKWebView(frame: .zero, configuration: config)
        webView.navigationDelegate = context.coordinator
        webView.uiDelegate = context.coordinator
        webView.load(URLRequest(url: URL(string: PeergosApp.url)!))
        return webView
    }

    func updateNSView(_ uiView: WKWebView, context: Context) {
    }

    class Coordinator: NSObject,  WKNavigationDelegate, WKDownloadDelegate, WKUIDelegate {
        // MARK: - WKNavigationDelegate

        // Handle <a download> links and Content-Disposition: attachment navigation actions
        func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction, decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
            if #available(macOS 11.3, *) {
                if navigationAction.shouldPerformDownload {
                    decisionHandler(.download)
                    return
                }
            }
            decisionHandler(.allow)
        }

        // Handle responses that should be downloaded rather than rendered
        func webView(_ webView: WKWebView, decidePolicyFor navigationResponse: WKNavigationResponse, decisionHandler: @escaping (WKNavigationResponsePolicy) -> Void) {
            if #available(macOS 11.3, *) {
                let isAttachment = (navigationResponse.response as? HTTPURLResponse)
                  .flatMap { $0.value(forHTTPHeaderField: "Content-Disposition") }
                  .map { $0.lowercased().hasPrefix("attachment") } ?? false
                if isAttachment || !navigationResponse.canShowMIMEType {
                    decisionHandler(.download)
                    return
                }
            }
            decisionHandler(.allow)
        }

        // Called when a navigation action becomes a download (macOS 11.3+)
        @available(macOS 11.3, *)
        func webView(_ webView: WKWebView, navigationAction: WKNavigationAction, didBecome download: WKDownload) {
            download.delegate = self
        }

        // Called when a navigation response becomes a download (macOS 11.3+)
        @available(macOS 11.3, *)
        func webView(_ webView: WKWebView, navigationResponse: WKNavigationResponse, didBecome download: WKDownload) {
            download.delegate = self
        }

        // MARK: - WKUIDelegate

        // window.open and target=_blank: with no handler WebKit does nothing, so hand them to the browser
        func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration, for navigationAction: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? {
            if let url = navigationAction.request.url, ["http", "https", "mailto"].contains(url.scheme?.lowercased() ?? "") {
                NSWorkspace.shared.open(url)
            }
            return nil
        }

        // Present the native file picker for <input type="file">
        func webView(_ webView: WKWebView, runOpenPanelWith parameters: WKOpenPanelParameters, initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping ([URL]?) -> Void) {
            let openPanel = NSOpenPanel()
            openPanel.allowsMultipleSelection = parameters.allowsMultipleSelection
            openPanel.canChooseDirectories = parameters.allowsDirectories
            openPanel.canChooseFiles = true
            openPanel.begin { result in
                completionHandler(result == .OK ? openPanel.urls : nil)
            }
        }

        // MARK: - WKDownloadDelegate

        @available(macOS 11.3, *)
        func download(_ download: WKDownload, decideDestinationUsing response: URLResponse, suggestedFilename: String, completionHandler: @escaping (URL?) -> Void) {
            let savePanel = NSSavePanel()
            savePanel.nameFieldStringValue = suggestedFilename
            savePanel.begin { result in
                completionHandler(result == .OK ? savePanel.url : nil)
            }
        }

        @available(macOS 11.3, *)
        func download(_ download: WKDownload, didFailWithError error: Error, resumeData: Data?) {
            let alert = NSAlert()
            alert.messageText = "Download Failed"
            alert.informativeText = error.localizedDescription
            alert.runModal()
        }

    }
}
