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
            AtMost(width: 240) { WeaveChip(text: missing ? L("出口已失效，已阻止") : model.exitTitle(choice), chosen: choice != .main, missing: missing) }
        }
        .buttonStyle(WeaveTapFeedback())
        .popover(isPresented: $choosing, arrowEdge: .bottom) {
            ExitList(model: model, choice: choice) { value in
                select(value)
                choosing = false
            }
        }
    }
}

/// The exits that a search leaves, in the order they are listed.
struct ExitMatches {
    struct Section { let subscription: UUID; let nodes: [ExitChoice] }
    let groups: [ExitChoice]
    let sections: [Section]

    init(query: String, groups: [CustomGroup], subscriptions: [UUID], nodes: (UUID) -> [String]) {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        self.groups = groups.filter { trimmed.isEmpty || $0.name.localizedCaseInsensitiveContains(trimmed) }.map { .group($0.id) }
        sections = subscriptions.compactMap { id in
            var names = nodes(id)
            if !trimmed.isEmpty {
                names = names.filter { ClashNodeNames.display($0).localizedCaseInsensitiveContains(trimmed) }
                // A subscription with nothing to offer would only leave its name behind.
                if names.isEmpty { return nil }
            }
            return Section(subscription: id, nodes: names.map { .node(id, $0) })
        }
    }

    var first: ExitChoice? { groups.first ?? sections.first?.nodes.first }
}

private struct ExitList: View {
    @ObservedObject var model: AppModel
    let choice: ExitChoice
    let select: (ExitChoice) -> Void
    @State private var query = ""
    @FocusState private var searching: Bool

    var body: some View {
        let matches = ExitMatches(query: query, groups: model.routing.groups, subscriptions: model.subscriptions.map(\.id),
                                  nodes: { model.nodes(of: $0) })
        let all = query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        VStack(alignment: .leading, spacing: 10) {
            TextField(L("搜索节点"), text: $query)
                .textFieldStyle(.plain)
                .focused($searching)
                .onSubmit { if !all, let first = matches.first { select(first) } }
                .padding(.horizontal, 11)
                .frame(height: 34)
                .background(Color.weaveHover, in: RoundedRectangle(cornerRadius: 10))
            ScrollViewReader { scroll in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 3) {
                        if all {
                            option(L("默认出口"), .main)
                            option(L("直连"), .direct)
                            option(L("阻止"), .reject)
                        }
                        if !matches.groups.isEmpty {
                            heading(L("我的策略组"))
                            ForEach(matches.groups, id: \.self) { option(model.exitTitle($0), $0) }
                        }
                        ForEach(matches.sections, id: \.subscription) { section in
                            heading(model.subscriptions.first { $0.id == section.subscription }?.name ?? "")
                            if all { option(L("自动选择"), .auto(section.subscription)) }
                            ForEach(section.nodes, id: \.self) { option(model.exitTitle($0), $0) }
                        }
                        if !all, matches.first == nil {
                            Text(L("没有匹配的节点")).font(.system(size: 13)).foregroundStyle(Color.weaveMuted)
                                .frame(maxWidth: .infinity, minHeight: 60)
                        }
                    }
                }
                .onAppear {
                    searching = true
                    if case .node = choice { scroll.scrollTo(choice, anchor: .center) }
                }
            }
            .frame(height: 320)
        }
        .padding(12)
        .frame(width: 330)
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
            .weaveHover(radius: 8, resting: value == choice ? .weaveSelection : .clear)
            .contentShape(Rectangle())
        }
        .buttonStyle(WeaveTapFeedback())
        .accessibilityAddTraits(value == choice ? .isSelected : [])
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
