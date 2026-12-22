import SwiftUI

/// Lightweight Markdown renderer for the server's minutes document.
/// It handles headings, bullets, numbered lists, quotes and paragraphs;
/// inline emphasis markers are stripped for clean reading without pulling in
/// a third-party Markdown dependency.
struct MarkdownLiteView: View {
    let markdown: String

    private enum Block {
        case h1(String)
        case h2(String)
        case h3(String)
        case bullet(String)
        case numbered(String)
        case quote(String)
        case paragraph(String)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            ForEach(Array(blocks.enumerated()), id: \.offset) { _, block in
                blockView(block)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .textSelection(.enabled)
    }

    private var blocks: [Block] {
        markdown.components(separatedBy: .newlines).compactMap { raw in
            let line = raw.trimmingCharacters(in: .whitespaces)
            if line.isEmpty || line == "---" || line == "***" || line == "___" { return nil }
            if line.hasPrefix("### ") { return .h3(String(line.dropFirst(4))) }
            if line.hasPrefix("## ") { return .h2(String(line.dropFirst(3))) }
            if line.hasPrefix("# ") { return .h1(String(line.dropFirst(2))) }
            if line.hasPrefix("> ") { return .quote(String(line.dropFirst(2))) }
            if line.hasPrefix("- ") || line.hasPrefix("* ") || line.hasPrefix("+ ") {
                return .bullet(String(line.dropFirst(2)))
            }
            if let range = line.range(of: "^\\d+[.、)]\\s+", options: .regularExpression) {
                return .numbered(String(line[range.upperBound...]))
            }
            return .paragraph(line)
        }
    }

    @ViewBuilder
    private func blockView(_ block: Block) -> some View {
        switch block {
        case .h1(let text):
            Text(clean(text))
                .font(.title3.weight(.bold))
                .foregroundStyle(Brand.onSurface)
                .padding(.top, 6)
                .fixedSize(horizontal: false, vertical: true)
        case .h2(let text):
            Text(clean(text))
                .font(.headline)
                .foregroundStyle(Brand.onSurface)
                .padding(.top, 4)
                .fixedSize(horizontal: false, vertical: true)
        case .h3(let text):
            Text(clean(text))
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(Brand.primary)
                .fixedSize(horizontal: false, vertical: true)
        case .bullet(let text):
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                Text("•")
                    .font(.subheadline.weight(.bold))
                    .foregroundStyle(Brand.secondary)
                Text(clean(text))
                    .font(.subheadline)
                    .foregroundStyle(Brand.onSurface)
                    .fixedSize(horizontal: false, vertical: true)
            }
        case .numbered(let text):
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                Text("•")
                    .font(.subheadline)
                    .foregroundStyle(Brand.secondary)
                Text(clean(text))
                    .font(.subheadline)
                    .foregroundStyle(Brand.onSurface)
                    .fixedSize(horizontal: false, vertical: true)
            }
        case .quote(let text):
            HStack(alignment: .top, spacing: 10) {
                RoundedRectangle(cornerRadius: 2)
                    .fill(Brand.outlineVariant)
                    .frame(width: 3)
                Text(clean(text))
                    .font(.subheadline)
                    .italic()
                    .foregroundStyle(Brand.onSurfaceVariant)
                    .fixedSize(horizontal: false, vertical: true)
            }
        case .paragraph(let text):
            Text(clean(text))
                .font(.subheadline)
                .foregroundStyle(Brand.onSurface)
                .lineSpacing(3)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    private func clean(_ raw: String) -> String {
        var text = raw
        for marker in ["**", "__", "`", "~~"] {
            text = text.replacingOccurrences(of: marker, with: "")
        }
        if text.hasPrefix("*") && text.hasSuffix("*") && text.count > 2 {
            text = String(text.dropFirst().dropLast())
        }
        return text
    }
}
