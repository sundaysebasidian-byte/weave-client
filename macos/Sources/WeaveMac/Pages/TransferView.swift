import SwiftUI

/// Two devices on one thread: this Mac sends or receives its subscriptions over the local network.
struct TransferView: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        WeavePage {
            PageHeader(title: "互传")
            HStack(spacing: 20) {
                device("laptopcomputer", "这台 Mac")
                WeaveStrands(stage: model.transferBusy ? .weaving : model.exportLink != nil ? .woven : .idle, home: false)
                    .frame(maxWidth: 420)
                    .frame(height: 104)
                device("iphone", "另一台设备")
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 4)
            .padding(.horizontal, 20)
            .modifier(OnPaper())
            HStack(alignment: .top, spacing: 16) {
                send
                receive
            }
            .fixedSize(horizontal: false, vertical: true)
            if !model.transferMessage.isEmpty {
                NoticeBar(symbol: model.transferFailed ? "exclamationmark.triangle" : "checkmark", text: L(model.transferMessage),
                          failed: model.transferFailed) { EmptyView() }
            }
            Text(L("仅限局域网，传一次或 5 分钟后失效"))
                .font(.system(size: 12))
                .foregroundStyle(Color.weaveMuted)
        }
        .animation(reduceMotion ? nil : .snappy(duration: 0.28), value: [model.exportLink != nil, model.transferMessage.isEmpty])
    }

    private func device(_ symbol: String, _ title: String) -> some View {
        VStack(spacing: 8) {
            Image(systemName: symbol)
                .font(.system(size: 24, weight: .light))
                .foregroundStyle(Color.weaveAccent)
                .frame(width: 56, height: 56)
                .background(WeavePalette.current.art == nil ? Color.weavePaper : .weaveHover, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
            Text(L(title)).font(.system(size: 12, weight: .medium)).foregroundStyle(Color.weaveInk)
                .lineLimit(1)
                .fixedSize()
        }
    }

    private func card<Content: View>(_ title: String, _ detail: String, @ViewBuilder _ content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            VStack(alignment: .leading, spacing: 3) {
                Text(L(title)).font(.system(size: 16, weight: .semibold)).foregroundStyle(Color.weaveInk)
                Text(detail).font(.system(size: 12)).foregroundStyle(Color.weaveMuted)
                    .fixedSize(horizontal: false, vertical: true)
            }
            content()
        }
        .padding(20)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .weaveRaised(radius: 16)
    }

    private var send: some View {
        card("发送", L("%@ 个订阅，端到端加密", model.subscriptions.count)) {
            if let link = model.exportLink {
                VStack(spacing: 12) {
                    QRCodeView(value: link.string)
                        .frame(width: 184, height: 184)
                        .padding(10)
                        .background(.white, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                    Text(link.confirmationCode)
                        .font(.system(size: 24, weight: .medium, design: .monospaced))
                        .tracking(4)
                        .foregroundStyle(Color.weaveInk)
                        .accessibilityLabel(L("确认短码：%@", link.confirmationCode))
                        .textSelection(.enabled)
                    HStack(spacing: 8) {
                        CopyButton(title: "复制链接") { model.copyTransferLink() }
                        Button(L("立即失效"), role: .destructive) { model.stopExport() }
                    }
                }
                .frame(maxWidth: .infinity)
                .transition(.opacity)
            } else {
                Image(systemName: "qrcode")
                    .font(.system(size: 46, weight: .ultraLight))
                    .foregroundStyle(Color.weaveMuted.opacity(0.7))
                    .frame(maxWidth: .infinity, minHeight: 84)
                    .accessibilityHidden(true)
                Spacer(minLength: 0)
                Button(L("生成传输码")) { model.startExport() }
                    .buttonStyle(.weavePrimary)
                    .disabled(model.subscriptions.isEmpty || model.transferBusy)
            }
            if !model.exportMessage.isEmpty { SheetNote(text: L(model.exportMessage)) }
        }
    }

    private var ready: Bool { !model.importLink.isEmpty && model.importConfirmationCode.count == 6 && !model.transferBusy }

    private var receive: some View {
        card("接收", L("粘贴链接，或识别二维码图片")) {
            SheetField(prompt: "weave://lan/…", text: $model.importLink, monospaced: true)
            SheetField(prompt: L("发送设备显示的 6 位短码"), text: $model.importConfirmationCode, monospaced: !model.importConfirmationCode.isEmpty)
                // A pasted code may come with spaces around or inside it.
                .onChange(of: model.importConfirmationCode) { _, code in
                    let digits = String(code.filter { $0.isASCII && $0.isNumber }.prefix(6))
                    if digits != code { model.importConfirmationCode = digits }
                }
                .onSubmit { if ready { model.importFromCurrentLink() } }
            Spacer(minLength: 0)
            HStack(spacing: 8) {
                Button(L("导入")) { model.importFromCurrentLink() }
                    .buttonStyle(.weavePrimary)
                    .disabled(!ready)
                Button(L("二维码图片")) { model.importQRCodeImage() }
                if model.transferBusy { ProgressView().controlSize(.small) }
            }
        }
    }
}

/// On a painting, loose content needs a sheet of paper under it.
struct OnPaper: ViewModifier {
    func body(content: Content) -> some View {
        if WeavePalette.current.art == nil { content } else { content.padding(.vertical, 12).weaveRaised(radius: 16) }
    }
}
