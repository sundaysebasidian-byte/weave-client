import SwiftUI

/// Where a rule sends its traffic: the default exit, direct, blocked, or a node of any subscription.
struct ExitPicker: View {
    @EnvironmentObject private var model: AppModel
    let choice: ExitChoice
    let select: (ExitChoice) -> Void
    @State private var choosing = false

    var body: some View {
        let missing = model.exitMissing(choice)
        Button { choosing = true } label: {
            HStack(spacing: 6) {
                if missing { Image(systemName: "exclamationmark.triangle") }
                Text(missing ? L("出口已失效，已阻止") : model.exitTitle(choice))
                    .lineLimit(1)
                    .truncationMode(.middle)
                Image(systemName: "chevron.up.chevron.down").font(.system(size: 9, weight: .semibold))
            }
            .font(.system(size: 13, weight: .medium))
            .foregroundStyle(missing ? Color.weaveError : Color.weaveInk)
            .padding(.horizontal, 12)
            .frame(height: 30)
            .background(Color.weaveSurfaceVariant.opacity(0.6), in: Capsule())
            .contentShape(Capsule())
        }
        .buttonStyle(.plain)
        .frame(maxWidth: 260, alignment: .trailing)
        .popover(isPresented: $choosing, arrowEdge: .bottom) {
            ExitList(model: model, choice: choice) { value in
                select(value)
                choosing = false
            }
        }
    }
}

private struct ExitList: View {
    @ObservedObject var model: AppModel
    let choice: ExitChoice
    let select: (ExitChoice) -> Void
    @State private var query = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            TextField(L("搜索节点"), text: $query)
                .textFieldStyle(.plain)
                .padding(.horizontal, 11)
                .frame(height: 34)
                .background(Color.weaveCanvas, in: RoundedRectangle(cornerRadius: 10))
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 3) {
                    option(L("默认出口"), .main)
                    option(L("直连"), .direct)
                    option(L("阻止"), .reject)
                    if !model.routing.groups.isEmpty {
                        heading(L("我的策略组"))
                        ForEach(model.routing.groups) { option($0.name, .group($0.id)) }
                    }
                    ForEach(model.subscriptions) { subscription in
                        heading(subscription.name)
                        option(L("自动选择"), .auto(subscription.id))
                        ForEach(nodes(subscription.id), id: \.self) { name in
                            option(ClashNodeNames.display(name), .node(subscription.id, name))
                        }
                    }
                }
            }
            .frame(height: 320)
        }
        .padding(12)
        .frame(width: 330)
    }

    private func nodes(_ id: UUID) -> [String] {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        let all = model.nodes(of: id)
        guard !trimmed.isEmpty else { return all }
        return all.filter { ClashNodeNames.display($0).localizedCaseInsensitiveContains(trimmed) }
    }

    private func heading(_ title: String) -> some View {
        Text(title)
            .font(.system(size: 11, weight: .semibold))
            .foregroundStyle(Color.weaveMuted)
            .padding(.horizontal, 11)
            .padding(.top, 8)
    }

    private func option(_ title: String, _ value: ExitChoice) -> some View {
        Button { select(value) } label: {
            HStack {
                Text(title).font(.system(size: 13)).lineLimit(1)
                Spacer()
                if value == choice { Image(systemName: "checkmark").font(.system(size: 11, weight: .bold)) }
            }
            .foregroundStyle(Color.weaveInk)
            .padding(.horizontal, 11)
            .frame(minHeight: 30)
            .background(value == choice ? Color.weavePrimaryContainer : .clear, in: RoundedRectangle(cornerRadius: 8))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}

extension AppModel {
    func exitTitle(_ choice: ExitChoice) -> String {
        func subscriptionName(_ id: UUID) -> String { subscriptions.first { $0.id == id }?.name ?? "" }
        return switch choice {
        case .main: L("默认出口")
        case .direct: L("直连")
        case .reject: L("阻止")
        case let .auto(id): "\(subscriptionName(id)) · \(L("自动选择"))"
        case let .node(_, name): ClashNodeNames.display(name)
        case let .group(id): routing.groups.first { $0.id == id }?.name ?? ""
        }
    }
}
