import ComposeEpubDemo
import SwiftUI

@main
struct ReaderApp: App {
    var body: some Scene {
        WindowGroup {
            ReaderView()
                .ignoresSafeArea()
        }
    }
}

private struct ReaderView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        IosReaderKt.createReaderViewController()
    }

    func updateUIViewController(_ controller: UIViewController, context: Context) {}
}
