package com.puredown.preview;

import com.puredown.table.PureDownTableParser;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class PureDownHtmlGenerator {
    private static final Pattern WIKILINK_PATTERN = Pattern.compile("\\[\\[([^|\\]]+)(?:\\|([^\\]]+))?\\]\\]");
    private static final Pattern TAG_PATTERN = Pattern.compile("(?<=\\s|^)#([a-zA-Z0-9_-]+)(?=\\s|$)");
    private static final Pattern IMAGE_PATTERN = Pattern.compile("!\\[([^\\]]*)\\]\\(([^\\)]+)\\)");
    private static final Pattern LINK_PATTERN = Pattern.compile("\\[([^\\]]+)\\]\\(([^\\)]+)\\)");
    private static final Pattern BOLD_PATTERN = Pattern.compile("(\\*\\*|__)(.*?)\\1");
    private static final Pattern ITALIC_PATTERN = Pattern.compile("(?<!\\*)(\\*|_)(.*?)\\1(?!\\*)");
    private static final Pattern STRIKE_PATTERN = Pattern.compile("~~(.*?)~~");
    private static final Pattern MARK_PATTERN = Pattern.compile("==([^=\\n]+?)==;".replace(";", ""));
    private static final Pattern SUB_PATTERN = Pattern.compile("(?<!~)~([^\\s~]+?)~(?!~)");
    private static final Pattern SUP_PATTERN = Pattern.compile("(?<!\\^)\\^([^\\s\\^]+?)\\^(?!\\^)");
    private static final Pattern FOOTNOTE_REF_PATTERN = Pattern.compile("\\[\\^([a-zA-Z0-9_-]+)\\]");
    private static final Pattern FOOTNOTE_DEF_PATTERN = Pattern.compile("^\\[\\^([a-zA-Z0-9_-]+)\\]:\\s*(.*)$");
    private static final Pattern CODE_PATTERN = Pattern.compile("`([^`]+)`");
    private static final Pattern MATH_INLINE_PATTERN = Pattern.compile("(^|[^\\\\$])\\$([^\\s\\$](?:[^\\$]*?[^\\s\\$])?)\\$");
    private static final Pattern CALLOUT_START_PATTERN = Pattern.compile("^>\\s*\\[!([a-zA-Z_-]+)\\](?:\\s+(.*))?$");
    private static final Pattern TOC_PATTERN = Pattern.compile("^\\[\\[?TOC\\]?\\]$", Pattern.CASE_INSENSITIVE);
    private static final Pattern TASK_LIST_PATTERN = Pattern.compile("^[-*+]\\s+\\[([ xX])\\]\\s*(.*)$");
    private static final Pattern UNORDERED_LIST_PATTERN = Pattern.compile("^[-*+]\\s+(.*)$");
    private static final Pattern ORDERED_LIST_PATTERN = Pattern.compile("^(\\d+)\\.\\s+(.*)$");
    private static final Pattern HTML_BLOCK_PATTERN = Pattern.compile(
            "^</?(?:table|thead|tbody|tfoot|tr|th|td|div|p|blockquote|pre|details|summary|section|article|header|footer|nav|ul|ol|li|figure|figcaption|h[1-6]|span|b|i|u|s|strong|em|kbd|mark|sub|sup|br|hr|img|a|code|input|form|select|option|button|font|center)(?:\\s+[^>]*)?/?>.*$",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern INLINE_HTML_TAG = Pattern.compile("</?[a-zA-Z][a-zA-Z0-9]*(?:\\s+[^<>]*)?/?>");

    private PureDownHtmlGenerator() {}

    public static class TocEntry {
        public final int level;
        public final String title;
        public final String slug;

        public TocEntry(int level, String title, String slug) {
            this.level = level;
            this.title = title;
            this.slug = slug;
        }
    }

    private enum ListType {
        ORDERED,
        UNORDERED,
        TASK
    }

    private static class ListItemInfo {
        final ListType type;
        final int indent;
        final int startNum;
        final boolean checked;
        final String content;

        ListItemInfo(ListType type, int indent, int startNum, boolean checked, String content) {
            this.type = type;
            this.indent = indent;
            this.startNum = startNum;
            this.checked = checked;
            this.content = content;
        }
    }

    private static class ListStackFrame {
        final ListType type;
        final int indent;
        boolean hasOpenItem = false;

        ListStackFrame(ListType type, int indent) {
            this.type = type;
            this.indent = indent;
        }
    }

    private static int calculateIndent(String line) {
        int count = 0;
        for (int idx = 0; idx < line.length(); idx++) {
            char c = line.charAt(idx);
            if (c == ' ') {
                count++;
            } else if (c == '\t') {
                count += 4;
            } else {
                break;
            }
        }
        return count;
    }

    private static ListItemInfo parseListItem(String rawLine) {
        if (rawLine == null) return null;
        int indent = calculateIndent(rawLine);
        String trimmed = rawLine.trim();
        if (trimmed.isEmpty()) return null;

        Matcher taskM = TASK_LIST_PATTERN.matcher(trimmed);
        if (taskM.matches()) {
            boolean checked = !" ".equals(taskM.group(1));
            return new ListItemInfo(ListType.TASK, indent, 1, checked, taskM.group(2));
        }

        Matcher unorderedM = UNORDERED_LIST_PATTERN.matcher(trimmed);
        if (unorderedM.matches()) {
            return new ListItemInfo(ListType.UNORDERED, indent, 1, false, unorderedM.group(1));
        }

        Matcher orderedM = ORDERED_LIST_PATTERN.matcher(trimmed);
        if (orderedM.matches()) {
            int startNum = 1;
            try {
                startNum = Integer.parseInt(orderedM.group(1));
            } catch (NumberFormatException ignored) {}
            return new ListItemInfo(ListType.ORDERED, indent, startNum, false, orderedM.group(2));
        }

        return null;
    }

    public static String generateHtml(String markdown) {
        if (markdown == null) return "";
        String[] rawLines = markdown.split("\n", -1);
        StringBuilder out = new StringBuilder();
        List<TocEntry> tocList = new ArrayList<>();
        Set<String> usedSlugs = new HashSet<>();
        Map<String, String> footnotes = new LinkedHashMap<>();

        int i = 0;
        boolean inHtmlTable = false;

        // 0. YAML Front Matter Parser (if starts at line 0 with ---)
        if (rawLines.length > 0 && rawLines[0].trim().equals("---")) {
            int endYaml = -1;
            for (int k = 1; k < rawLines.length; k++) {
                if (rawLines[k].trim().equals("---") || rawLines[k].trim().equals("...")) {
                    endYaml = k;
                    break;
                }
            }
            if (endYaml != -1) {
                renderFrontMatter(rawLines, 1, endYaml, out);
                i = endYaml + 1;
            }
        }

        while (i < rawLines.length) {
            String line = rawLines[i];
            String trimmed = line.trim();

            // 1. [TOC] marker
            if (TOC_PATTERN.matcher(trimmed).matches()) {
                out.append("<!--IN_DOC_TOC_PLACEHOLDER-->\n");
                i++;
                continue;
            }

            // 1.5 Footnote definitions: [^id]: ...
            Matcher fnDefMatch = FOOTNOTE_DEF_PATTERN.matcher(trimmed);
            if (fnDefMatch.matches()) {
                String fnId = fnDefMatch.group(1);
                StringBuilder fnContent = new StringBuilder(fnDefMatch.group(2).trim());
                i++;
                while (i < rawLines.length && (rawLines[i].startsWith("    ") || rawLines[i].startsWith("\t") ||
                        (!rawLines[i].trim().isEmpty() && !rawLines[i].trim().startsWith("[^") && !rawLines[i].trim().startsWith("#")))) {
                    if (!rawLines[i].trim().isEmpty()) {
                        fnContent.append(" ").append(rawLines[i].trim());
                    }
                    i++;
                }
                footnotes.put(fnId, fnContent.toString());
                continue;
            }

            // 2. Code fence
            if (trimmed.startsWith("```")) {
                String lang = trimmed.substring(3).trim().toLowerCase();
                List<String> codeLines = new ArrayList<>();
                int startLine = i;
                i++;
                while (i < rawLines.length && !rawLines[i].trim().startsWith("```")) {
                    codeLines.add(rawLines[i]);
                    i++;
                }
                if (i < rawLines.length) i++; // skip closing fence

                renderCodeBlock(lang, codeLines, startLine, out);
                continue;
            }

            // 3. Math block $$
            if (trimmed.equals("$$") || (trimmed.startsWith("$$") && trimmed.endsWith("$$") && trimmed.length() > 2)) {
                if (trimmed.startsWith("$$") && trimmed.endsWith("$$") && trimmed.length() > 2) {
                    String math = trimmed.substring(2, trimmed.length() - 2).trim();
                    out.append("<div class=\"katex-display\" data-math=\"").append(escapeHtml(math))
                            .append("\" data-source-line=\"").append(i).append("\">$$")
                            .append(escapeHtml(math)).append("$$</div>\n");
                    i++;
                    continue;
                }
                List<String> mathLines = new ArrayList<>();
                int startLine = i;
                i++;
                while (i < rawLines.length && !rawLines[i].trim().equals("$$")) {
                    mathLines.add(rawLines[i]);
                    i++;
                }
                if (i < rawLines.length) i++;
                String formula = String.join("\n", mathLines).trim();
                out.append("<div class=\"katex-display\" data-math=\"").append(escapeHtml(formula))
                        .append("\" data-source-line=\"").append(startLine).append("\">$$\n")
                        .append(escapeHtml(formula))
                        .append("\n$$</div>\n");
                continue;
            }

            // 4. Obsidian Callouts
            Matcher calloutMatch = CALLOUT_START_PATTERN.matcher(trimmed);
            if (calloutMatch.find()) {
                String calloutType = calloutMatch.group(1).toLowerCase();
                String rawTitle = calloutMatch.group(2);
                String calloutTitle = (rawTitle != null && !rawTitle.trim().isEmpty())
                        ? rawTitle.trim()
                        : Character.toUpperCase(calloutType.charAt(0)) + calloutType.substring(1);
                int startLine = i;
                List<String> calloutBody = new ArrayList<>();
                i++;

                while (i < rawLines.length && (rawLines[i].trim().startsWith(">") || rawLines[i].trim().isEmpty())) {
                    String raw = rawLines[i].trim();
                    if (raw.startsWith(">")) {
                        calloutBody.add(raw.substring(1).trim());
                    } else if (raw.isEmpty()) {
                        calloutBody.add("");
                    }
                    i++;
                }

                String iconSvg = getCalloutIconSvg(calloutType);
                out.append("<div class=\"callout callout-").append(calloutType).append("\" data-source-line=\"").append(startLine).append("\">\n")
                        .append("  <div class=\"callout-title\">\n")
                        .append("    <span class=\"callout-icon\">").append(iconSvg).append("</span>\n")
                        .append("    <span>").append(escapeHtml(calloutTitle)).append("</span>\n")
                        .append("  </div>\n")
                        .append("  <div class=\"callout-content\">\n");

                for (String bodyLine : calloutBody) {
                    if (!bodyLine.trim().isEmpty()) {
                        out.append("    <p>").append(formatInline(bodyLine)).append("</p>\n");
                    }
                }
                out.append("  </div>\n</div>\n");
                continue;
            }

            // 5. Headings (# H1 to ###### H6)
            if (trimmed.startsWith("#")) {
                int level = 0;
                while (level < trimmed.length() && trimmed.charAt(level) == '#') {
                    level++;
                }
                if (level >= 1 && level <= 6 && trimmed.length() > level && trimmed.charAt(level) == ' ') {
                    String headingText = trimmed.substring(level + 1).trim();
                    String baseSlug = headingText.toLowerCase().replaceAll("[^a-z0-9_-]+", "-").replaceAll("^-+|-+$", "");
                    if (baseSlug.isEmpty()) baseSlug = "heading-" + i;
                    String slug = baseSlug;
                    int suffix = 2;
                    while (!usedSlugs.add(slug)) {
                        slug = baseSlug + "-" + suffix++;
                    }
                    tocList.add(new TocEntry(level, headingText, slug));

                    out.append("<h").append(level).append(" id=\"").append(slug).append("\" data-source-line=\"").append(i).append("\">")
                            .append(formatInline(headingText))
                            .append("</h").append(level).append(">\n");
                    i++;
                    continue;
                }
            }

            // 6. Markdown Pipe Tables
            if (PureDownTableParser.isTableLine(trimmed)) {
                List<LineEntry> tableLines = new ArrayList<>();
                while (i < rawLines.length && PureDownTableParser.isTableLine(rawLines[i].trim())) {
                    tableLines.add(new LineEntry(i, rawLines[i].trim()));
                    i++;
                }

                if (tableLines.size() >= 2) {
                    renderTable(tableLines, out);
                    continue;
                } else {
                    LineEntry single = tableLines.get(0);
                    out.append("<p data-source-line=\"").append(single.lineIndex).append("\">")
                            .append(formatInline(single.text)).append("</p>\n");
                    continue;
                }
            }

            // 6.5 Raw HTML tables and HTML block elements
            String lower = trimmed.toLowerCase();
            if (lower.startsWith("<table") || lower.startsWith("<thead") || lower.startsWith("<tbody")) {
                inHtmlTable = true;
            }
            if (lower.contains("</table>")) {
                inHtmlTable = false;
            }

            if (inHtmlTable || HTML_BLOCK_PATTERN.matcher(trimmed).matches()) {
                out.append(formatInline(line)).append("\n");
                i++;
                continue;
            }

            // 7. Horizontal Rule
            if (trimmed.matches("^(-{3,}|\\*{3,}|_{3,})$")) {
                out.append("<hr data-source-line=\"").append(i).append("\" />\n");
                i++;
                continue;
            }

            // 8. Lists
            ListItemInfo firstItem = parseListItem(line);
            if (firstItem != null) {
                Deque<ListStackFrame> listStack = new ArrayDeque<>();
                while (i < rawLines.length) {
                    String curRaw = rawLines[i];
                    String curTrimmed = curRaw.trim();
                    if (curTrimmed.isEmpty()) {
                        // Look ahead to check if list continues after blank lines
                        int nextIdx = i + 1;
                        while (nextIdx < rawLines.length && rawLines[nextIdx].trim().isEmpty()) {
                            nextIdx++;
                        }
                        if (nextIdx < rawLines.length) {
                            String nextRaw = rawLines[nextIdx];
                            String nextTrimmed = nextRaw.trim();
                            ListItemInfo nextItem = parseListItem(nextRaw);
                            int nextIndent = calculateIndent(nextRaw);
                            if (nextItem != null || (!listStack.isEmpty() && nextIndent > listStack.peek().indent) || 
                               (nextTrimmed.startsWith("```") && (nextIndent > 0 || (!listStack.isEmpty() && nextIndent >= listStack.peek().indent)))) {
                                i++;
                                continue;
                            }
                        }
                        break;
                    }

                    // Check for nested code block inside list item
                    if (curTrimmed.startsWith("```")) {
                        int fenceIndent = calculateIndent(curRaw);
                        if (!listStack.isEmpty() && fenceIndent < listStack.peek().indent && fenceIndent == 0) {
                            break;
                        }
                        String lang = curTrimmed.substring(3).trim().toLowerCase();
                        List<String> codeLines = new ArrayList<>();
                        int startLine = i;
                        i++;
                        while (i < rawLines.length && !rawLines[i].trim().startsWith("```")) {
                            String codeLine = rawLines[i];
                            int cIndent = calculateIndent(codeLine);
                            int strip = Math.min(fenceIndent, cIndent);
                            if (strip > 0 && codeLine.length() >= strip) {
                                codeLine = codeLine.substring(strip);
                            }
                            codeLines.add(codeLine);
                            i++;
                        }
                        if (i < rawLines.length) i++; // skip closing fence

                        renderCodeBlock(lang, codeLines, startLine, out);
                        continue;
                    }

                    ListItemInfo item = parseListItem(curRaw);
                    if (item != null) {
                        while (!listStack.isEmpty() && listStack.peek().indent > item.indent) {
                            ListStackFrame popped = listStack.pop();
                            if (popped.hasOpenItem) {
                                out.append("</li>\n");
                            }
                            out.append(popped.type == ListType.ORDERED ? "</ol>\n" : "</ul>\n");
                        }

                        if (listStack.isEmpty() || listStack.peek().indent < item.indent) {
                            ListStackFrame newFrame = new ListStackFrame(item.type, item.indent);
                            listStack.push(newFrame);
                            if (item.type == ListType.ORDERED) {
                                String startAttr = item.startNum != 1 ? " start=\"" + item.startNum + "\"" : "";
                                out.append("<ol").append(startAttr).append(">\n");
                            } else if (item.type == ListType.TASK) {
                                out.append("<ul class=\"task-list\">\n");
                            } else {
                                out.append("<ul>\n");
                            }
                        } else {
                            ListStackFrame top = listStack.peek();
                            if (top.type != item.type) {
                                if (top.hasOpenItem) {
                                    out.append("</li>\n");
                                    top.hasOpenItem = false;
                                }
                                listStack.pop();
                                out.append(top.type == ListType.ORDERED ? "</ol>\n" : "</ul>\n");

                                ListStackFrame newFrame = new ListStackFrame(item.type, item.indent);
                                listStack.push(newFrame);
                                if (item.type == ListType.ORDERED) {
                                    String startAttr = item.startNum != 1 ? " start=\"" + item.startNum + "\"" : "";
                                    out.append("<ol").append(startAttr).append(">\n");
                                } else if (item.type == ListType.TASK) {
                                    out.append("<ul class=\"task-list\">\n");
                                } else {
                                    out.append("<ul>\n");
                                }
                            } else {
                                if (top.hasOpenItem) {
                                    out.append("</li>\n");
                                    top.hasOpenItem = false;
                                }
                            }
                        }

                        ListStackFrame current = listStack.peek();
                        if (item.type == ListType.TASK) {
                            String checkedAttr = item.checked ? "checked " : "";
                            out.append("  <li class=\"task-list-item\" data-source-line=\"").append(i).append("\">")
                                    .append("<input type=\"checkbox\" ").append(checkedAttr).append("data-source-line=\"").append(i).append("\" /> ")
                                    .append(formatInline(item.content));
                        } else {
                            out.append("  <li data-source-line=\"").append(i).append("\">")
                                    .append(formatInline(item.content));
                        }
                        current.hasOpenItem = true;
                        i++;
                    } else {
                        int indent = calculateIndent(curRaw);
                        if (!listStack.isEmpty() && indent > listStack.peek().indent) {
                            out.append("<br />").append(formatInline(curTrimmed));
                            i++;
                        } else {
                            break;
                        }
                    }
                }

                while (!listStack.isEmpty()) {
                    ListStackFrame popped = listStack.pop();
                    if (popped.hasOpenItem) {
                        out.append("</li>\n");
                    }
                    out.append(popped.type == ListType.ORDERED ? "</ol>\n" : "</ul>\n");
                }
                continue;
            }

            // 9. Blockquote
            if (trimmed.startsWith(">")) {
                int startLine = i;
                List<String> bqLines = new ArrayList<>();
                while (i < rawLines.length && (rawLines[i].trim().startsWith(">") || 
                       (rawLines[i].trim().isEmpty() && i + 1 < rawLines.length && rawLines[i + 1].trim().startsWith(">")))) {
                    String bqTrimmed = rawLines[i].trim();
                    if (bqTrimmed.startsWith(">")) {
                        bqLines.add(bqTrimmed.substring(1).trim());
                    } else {
                        bqLines.add("");
                    }
                    i++;
                }

                out.append("<blockquote data-source-line=\"").append(startLine).append("\">\n");
                StringBuilder pBuilder = new StringBuilder();
                for (String bqLine : bqLines) {
                    if (bqLine.isEmpty()) {
                        if (pBuilder.length() > 0) {
                            out.append("  <p>").append(pBuilder).append("</p>\n");
                            pBuilder.setLength(0);
                        }
                    } else {
                        if (pBuilder.length() > 0) {
                            pBuilder.append("<br />\n    ");
                        }
                        pBuilder.append(formatInline(bqLine));
                    }
                }
                if (pBuilder.length() > 0) {
                    out.append("  <p>").append(pBuilder).append("</p>\n");
                }
                out.append("</blockquote>\n");
                continue;
            }

            // 10. Blank line
            if (trimmed.isEmpty()) {
                i++;
                continue;
            }

            // 11. Paragraph
            out.append("<p data-source-line=\"").append(i).append("\">")
                    .append(formatInline(trimmed))
                    .append("</p>\n");
            i++;
        }

        if (inHtmlTable) {
            out.append("</table>\n");
        }

        // Render Footnotes section if any
        if (!footnotes.isEmpty()) {
            String sectionTitle = com.puredown.i18n.PureDownI18n.message("参考脚注", "Footnotes");
            String backrefTitle = com.puredown.i18n.PureDownI18n.message("返回原文", "Jump back");
            out.append("<div class=\"footnotes-section\">\n");
            out.append("  <h4>").append(sectionTitle).append("</h4>\n");
            out.append("  <ol>\n");
            for (Map.Entry<String, String> entry : footnotes.entrySet()) {
                String id = entry.getKey();
                String content = formatInline(entry.getValue());
                out.append("    <li id=\"fn-").append(id).append("\">")
                        .append(content)
                        .append(" <a href=\"#fnref-").append(id).append("\" class=\"footnote-backref\" title=\"")
                        .append(backrefTitle).append("\">↩</a></li>\n");
            }
            out.append("  </ol>\n</div>\n");
        }

        String result = out.toString();

        // If in-doc TOC placeholder exists, generate HTML TOC tree
        if (result.contains("<!--IN_DOC_TOC_PLACEHOLDER-->")) {
            String tocTitle = com.puredown.i18n.PureDownI18n.message("📑 目录大纲", "📑 Table of Contents");
            StringBuilder tocBuilder = new StringBuilder();
            tocBuilder.append("<div class=\"in-doc-toc\">\n")
                    .append("  <div class=\"in-doc-toc-title\">").append(tocTitle).append("</div>\n")
                    .append("  <ul>\n");
            for (TocEntry entry : tocList) {
                int indent = Math.max(0, (entry.level - 1) * 16);
                tocBuilder.append("    <li style=\"margin-left: ").append(indent).append("px;\">")
                        .append("<a href=\"#").append(entry.slug).append("\">")
                        .append(escapeHtml(entry.title))
                        .append("</a></li>\n");
            }
            tocBuilder.append("  </ul>\n</div>\n");
            result = result.replace("<!--IN_DOC_TOC_PLACEHOLDER-->", tocBuilder.toString());
        }

        return result;
    }

    private static void renderCodeBlock(String lang, List<String> codeLines, int startLine, StringBuilder out) {
        String rawCode = String.join("\n", codeLines);
        String codeContent = escapeHtml(rawCode);
        if ("mermaid".equals(lang)) {
            out.append("<div class=\"mermaid\" data-source-line=\"").append(startLine).append("\">")
                    .append(codeContent)
                    .append("</div>\n");
        } else {
            String displayLang = lang.isEmpty() ? "text" : lang;
            boolean isExecutable = isExecutableCommand(lang, rawCode);

            String copyTitle = com.puredown.i18n.PureDownI18n.message("复制代码", "Copy code");
            String copyBtnText = com.puredown.i18n.PureDownI18n.message("📋 复制", "📋 Copy");
            String runTitle = com.puredown.i18n.PureDownI18n.message("快速执行命令", "Quick Run command");
            String runBtnText = com.puredown.i18n.PureDownI18n.message("▶️ 执行", "▶️ Run");

            out.append("<div class=\"code-block-wrapper\" data-source-line=\"").append(startLine).append("\">\n")
                    .append("  <div class=\"code-header\">\n")
                    .append("    <span class=\"code-lang\">").append(escapeHtml(displayLang)).append("</span>\n")
                    .append("    <div class=\"code-actions\">\n");

            if (isExecutable) {
                out.append("      <button class=\"run-button\" onclick=\"executeCode(this)\" title=\"")
                        .append(runTitle).append("\">").append(runBtnText).append("</button>\n");
            }

            out.append("      <button class=\"copy-button\" onclick=\"copyCode(this)\" title=\"")
                        .append(copyTitle).append("\">").append(copyBtnText).append("</button>\n")
                    .append("    </div>\n")
                    .append("  </div>\n")
                    .append("  <pre><code class=\"language-").append(displayLang).append("\">")
                    .append(codeContent)
                    .append("</code></pre>\n")
                    .append("</div>\n");
        }
    }

    private static boolean isExecutableCommand(String lang, String rawCode) {
        if (lang == null) lang = "";
        String l = lang.trim().toLowerCase();
        if (l.equals("bash") || l.equals("sh") || l.equals("shell") ||
                l.equals("zsh") || l.equals("curl") || l.equals("cmd") ||
                l.equals("powershell") || l.equals("terminal")) {
            return true;
        }
        if (rawCode != null) {
            String trimmed = rawCode.trim();
            if (trimmed.startsWith("curl ") || trimmed.startsWith("curl\n") ||
                    trimmed.startsWith("http ") || trimmed.startsWith("wget ") ||
                    trimmed.startsWith("./") || trimmed.startsWith("git ") ||
                    trimmed.startsWith("docker ") || trimmed.startsWith("npm ") ||
                    trimmed.startsWith("yarn ") || trimmed.startsWith("pnpm ") ||
                    trimmed.startsWith("gradlew ") || trimmed.startsWith("./gradlew")) {
                return true;
            }
        }
        return false;
    }

    private static void renderFrontMatter(String[] rawLines, int start, int end, StringBuilder out) {
        String title = null;
        String date = null;
        String author = null;
        List<String> tags = new ArrayList<>();
        List<String> otherProps = new ArrayList<>();

        for (int k = start; k < end; k++) {
            String l = rawLines[k].trim();
            if (l.isEmpty()) continue;
            int colonIdx = l.indexOf(':');
            if (colonIdx > 0) {
                String key = l.substring(0, colonIdx).trim();
                String val = l.substring(colonIdx + 1).trim();
                if ((val.startsWith("\"") && val.endsWith("\"")) || (val.startsWith("'") && val.endsWith("'"))) {
                    val = val.substring(1, val.length() - 1);
                }

                if ("title".equalsIgnoreCase(key)) {
                    title = val;
                } else if ("date".equalsIgnoreCase(key)) {
                    date = val;
                } else if ("author".equalsIgnoreCase(key)) {
                    author = val;
                } else if ("tags".equalsIgnoreCase(key) || "tag".equalsIgnoreCase(key)) {
                    if (val.startsWith("[") && val.endsWith("]")) {
                        String[] arr = val.substring(1, val.length() - 1).split(",");
                        for (String t : arr) {
                            String trimmedTag = t.trim().replaceAll("^['\"]|['\"]$", "");
                            if (!trimmedTag.isEmpty()) tags.add(trimmedTag);
                        }
                    } else if (!val.isEmpty()) {
                        tags.add(val);
                    }
                } else {
                    otherProps.add(key + ": " + val);
                }
            }
        }

        out.append("<div class=\"front-matter-card\">\n");
        if (title != null && !title.isEmpty()) {
            out.append("  <div class=\"front-matter-title\">").append(escapeHtml(title)).append("</div>\n");
        }
        out.append("  <div class=\"front-matter-meta\">\n");
        if (date != null && !date.isEmpty()) {
            out.append("    <span>📅 ").append(escapeHtml(date)).append("</span>\n");
        }
        if (author != null && !author.isEmpty()) {
            out.append("    <span>✍️ ").append(escapeHtml(author)).append("</span>\n");
        }
        if (!tags.isEmpty()) {
            out.append("    <span>🏷️ ");
            for (String tag : tags) {
                out.append("<span class=\"front-matter-tag\">").append(escapeHtml(tag)).append("</span> ");
            }
            out.append("</span>\n");
        }
        for (String prop : otherProps) {
            out.append("    <span>🔹 ").append(escapeHtml(prop)).append("</span>\n");
        }
        out.append("  </div>\n</div>\n");
    }

    private static class LineEntry {
        final int lineIndex;
        final String text;
        LineEntry(int lineIndex, String text) {
            this.lineIndex = lineIndex;
            this.text = text;
        }
    }

    private static void renderTable(List<LineEntry> tableLines, StringBuilder out) {
        int startLine = tableLines.get(0).lineIndex;
        List<String> headerCells = PureDownTableParser.splitPipes(tableLines.get(0).text);
        int sepIdx = -1;
        List<String> alignments = new ArrayList<>();

        if (tableLines.size() > 1 && PureDownTableParser.isSeparatorLine(tableLines.get(1).text)) {
            sepIdx = 1;
            List<String> sepCells = PureDownTableParser.splitPipes(tableLines.get(1).text);
            for (String c : sepCells) {
                String t = c.trim();
                if (t.startsWith(":") && t.endsWith(":")) {
                    alignments.add("center");
                } else if (t.endsWith(":")) {
                    alignments.add("right");
                } else if (t.startsWith(":")) {
                    alignments.add("left");
                } else {
                    alignments.add("left");
                }
            }
        }

        while (alignments.size() < headerCells.size()) {
            alignments.add("left");
        }

        out.append("<table data-source-line=\"").append(startLine).append("\">\n");
        out.append("  <thead>\n    <tr>\n");
        for (int idx = 0; idx < headerCells.size(); idx++) {
            String align = idx < alignments.size() ? alignments.get(idx) : "left";
            out.append("      <th style=\"text-align: ").append(align).append(";\">")
                    .append(formatInline(headerCells.get(idx)))
                    .append("</th>\n");
        }
        out.append("    </tr>\n  </thead>\n");

        int dataStart = (sepIdx != -1) ? 2 : 1;
        if (dataStart < tableLines.size()) {
            out.append("  <tbody>\n");
            for (int r = dataStart; r < tableLines.size(); r++) {
                LineEntry entry = tableLines.get(r);
                List<String> cells = PureDownTableParser.splitPipes(entry.text);
                out.append("    <tr data-source-line=\"").append(entry.lineIndex).append("\">\n");
                for (int idx = 0; idx < headerCells.size(); idx++) {
                    String align = idx < alignments.size() ? alignments.get(idx) : "left";
                    String content = idx < cells.size() ? cells.get(idx) : "";
                    out.append("      <td style=\"text-align: ").append(align).append(";\">")
                            .append(formatInline(content))
                            .append("</td>\n");
                }
                out.append("    </tr>\n");
            }
            out.append("  </tbody>\n");
        }
        out.append("</table>\n");
    }

    public static String formatInline(String text) {
        if (text == null) return "";

        // 1. Protect inline code `...`
        List<String> codeSnippets = new ArrayList<>();
        Matcher codeMatcher = CODE_PATTERN.matcher(text);
        StringBuilder codeSb = new StringBuilder();
        while (codeMatcher.find()) {
            int codeIdx = codeSnippets.size();
            codeSnippets.add("<code>" + escapeHtml(codeMatcher.group(1)) + "</code>");
            codeMatcher.appendReplacement(codeSb, "\uE002" + codeIdx + "\uE003");
        }
        codeMatcher.appendTail(codeSb);
        String s = codeSb.toString();

        // 2. Protect inline math: $formula$
        List<String> mathFormulas = new ArrayList<>();
        Matcher mathMatcher = MATH_INLINE_PATTERN.matcher(s);
        StringBuilder mathTokenSb = new StringBuilder();
        while (mathMatcher.find()) {
            String prefix = mathMatcher.group(1);
            String formula = mathMatcher.group(2);
            int mathIdx = mathFormulas.size();
            mathFormulas.add(formula);
            mathMatcher.appendReplacement(mathTokenSb, Matcher.quoteReplacement(prefix) + "\uE006" + mathIdx + "\uE007");
        }
        mathMatcher.appendTail(mathTokenSb);
        s = mathTokenSb.toString();

        // 3. Protect HTML tags
        List<String> htmlTags = new ArrayList<>();
        Matcher tagMatcher = INLINE_HTML_TAG.matcher(s);
        StringBuilder tokenizedSb = new StringBuilder();
        while (tagMatcher.find()) {
            int tagIdx = htmlTags.size();
            htmlTags.add(tagMatcher.group(0));
            tagMatcher.appendReplacement(tokenizedSb, "\uE000" + tagIdx + "\uE001");
        }
        tagMatcher.appendTail(tokenizedSb);
        s = tokenizedSb.toString();

        s = escapeHtml(s);

        // 4. Images: ![alt](url) -> Clickable Lightbox images!
        Matcher imgMatcher = IMAGE_PATTERN.matcher(s);
        StringBuilder imgSb = new StringBuilder();
        while (imgMatcher.find()) {
            String alt = imgMatcher.group(1);
            String url = imgMatcher.group(2);
            String zoomTitle = com.puredown.i18n.PureDownI18n.message("点击放大预览", "Click to zoom preview");
            imgMatcher.appendReplacement(imgSb, "<img class=\"zoomable-img\" src=\"" + Matcher.quoteReplacement(url) + "\" alt=\"" + Matcher.quoteReplacement(alt) + "\" onclick=\"openLightbox(this)\" title=\"" + zoomTitle + "\" />");
        }
        imgMatcher.appendTail(imgSb);
        s = imgSb.toString();

        // 5. Footnote references: [^id]
        Matcher fnRefMatcher = FOOTNOTE_REF_PATTERN.matcher(s);
        StringBuilder fnRefSb = new StringBuilder();
        while (fnRefMatcher.find()) {
            String fnId = fnRefMatcher.group(1);
            fnRefMatcher.appendReplacement(fnRefSb, "<sup class=\"footnote-ref\"><a href=\"#fn-" +
                    Matcher.quoteReplacement(fnId) + "\" id=\"fnref-" + Matcher.quoteReplacement(fnId) + "\">[" +
                    Matcher.quoteReplacement(fnId) + "]</a></sup>");
        }
        fnRefMatcher.appendTail(fnRefSb);
        s = fnRefSb.toString();

        // 6. WikiLinks: [[Target|Alias]] or [[Target]]
        Matcher wikiMatcher = WIKILINK_PATTERN.matcher(s);
        StringBuilder wikiSb = new StringBuilder();
        while (wikiMatcher.find()) {
            String target = wikiMatcher.group(1);
            String rawAlias = wikiMatcher.group(2);
            String alias = (rawAlias != null && !rawAlias.isEmpty()) ? rawAlias : target;
            wikiMatcher.appendReplacement(wikiSb, "<a class=\"wikilink\" href=\"#\" data-target-note=\"" +
                    Matcher.quoteReplacement(target) + "\">" + Matcher.quoteReplacement(alias) + "</a>");
        }
        wikiMatcher.appendTail(wikiSb);
        s = wikiSb.toString();

        // 7. Standard Links: [text](url)
        Matcher linkMatcher = LINK_PATTERN.matcher(s);
        StringBuilder linkSb = new StringBuilder();
        while (linkMatcher.find()) {
            String linkText = linkMatcher.group(1);
            String url = linkMatcher.group(2);
            linkMatcher.appendReplacement(linkSb, "<a href=\"" + Matcher.quoteReplacement(url) + "\" target=\"_blank\">" + Matcher.quoteReplacement(linkText) + "</a>");
        }
        linkMatcher.appendTail(linkSb);
        s = linkSb.toString();

        // 8. Tags: #tag
        Matcher tagPattMatcher = TAG_PATTERN.matcher(s);
        StringBuilder tagSb = new StringBuilder();
        while (tagPattMatcher.find()) {
            String tag = tagPattMatcher.group(1);
            tagPattMatcher.appendReplacement(tagSb, "<span class=\"markdown-tag\">#" + Matcher.quoteReplacement(tag) + "</span>");
        }
        tagPattMatcher.appendTail(tagSb);
        s = tagSb.toString();

        // 9. Mark / Highlight: ==text==
        Matcher markMatcher = MARK_PATTERN.matcher(s);
        StringBuilder markSb = new StringBuilder();
        while (markMatcher.find()) {
            String mText = markMatcher.group(1);
            markMatcher.appendReplacement(markSb, "<mark class=\"markdown-highlight\">" + Matcher.quoteReplacement(mText) + "</mark>");
        }
        markMatcher.appendTail(markSb);
        s = markSb.toString();

        // 10. Bold: **text**
        Matcher boldMatcher = BOLD_PATTERN.matcher(s);
        StringBuilder boldSb = new StringBuilder();
        while (boldMatcher.find()) {
            String bText = boldMatcher.group(2);
            boldMatcher.appendReplacement(boldSb, "<strong>" + Matcher.quoteReplacement(bText) + "</strong>");
        }
        boldMatcher.appendTail(boldSb);
        s = boldSb.toString();

        // 11. Italic: *text*
        Matcher italicMatcher = ITALIC_PATTERN.matcher(s);
        StringBuilder italicSb = new StringBuilder();
        while (italicMatcher.find()) {
            String iText = italicMatcher.group(2);
            italicMatcher.appendReplacement(italicSb, "<em>" + Matcher.quoteReplacement(iText) + "</em>");
        }
        italicMatcher.appendTail(italicSb);
        s = italicSb.toString();

        // 12. Strikethrough: ~~text~~
        Matcher strikeMatcher = STRIKE_PATTERN.matcher(s);
        StringBuilder strikeSb = new StringBuilder();
        while (strikeMatcher.find()) {
            String stText = strikeMatcher.group(1);
            strikeMatcher.appendReplacement(strikeSb, "<del>" + Matcher.quoteReplacement(stText) + "</del>");
        }
        strikeMatcher.appendTail(strikeSb);
        s = strikeSb.toString();

        // 13. Subscript: ~text~ (e.g. H~2~O)
        Matcher subMatcher = SUB_PATTERN.matcher(s);
        StringBuilder subSb = new StringBuilder();
        while (subMatcher.find()) {
            String subText = subMatcher.group(1);
            subMatcher.appendReplacement(subSb, "<sub>" + Matcher.quoteReplacement(subText) + "</sub>");
        }
        subMatcher.appendTail(subSb);
        s = subSb.toString();

        // 14. Superscript: ^text^ (e.g. n^2^)
        Matcher supMatcher = SUP_PATTERN.matcher(s);
        StringBuilder supSb = new StringBuilder();
        while (supMatcher.find()) {
            String supText = supMatcher.group(1);
            supMatcher.appendReplacement(supSb, "<sup>" + Matcher.quoteReplacement(supText) + "</sup>");
        }
        supMatcher.appendTail(supSb);
        s = supSb.toString();

        // Restore math inline formulas
        for (int idx = 0; idx < mathFormulas.size(); idx++) {
            String formula = mathFormulas.get(idx);
            s = s.replace("\uE006" + idx + "\uE007", "<span class=\"katex-inline\" data-math=\"" +
                    escapeHtml(formula) + "\">$" + escapeHtml(formula) + "$</span>");
        }

        // Restore preserved HTML tags
        for (int idx = 0; idx < htmlTags.size(); idx++) {
            s = s.replace("\uE000" + idx + "\uE001", htmlTags.get(idx));
        }

        // Restore protected inline code
        for (int idx = 0; idx < codeSnippets.size(); idx++) {
            s = s.replace("\uE002" + idx + "\uE003", codeSnippets.get(idx));
        }

        return s;
    }

    public static String escapeHtml(String text) {
        if (text == null) return "";
        return text.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private static String getCalloutIconSvg(String type) {
        switch (type) {
            case "tip":
            case "success":
                return "<svg viewBox=\"0 0 16 16\" fill=\"#2e7d32\" width=\"16\" height=\"16\"><path d=\"M8 1a7 7 0 1 0 7 7A7 7 0 0 0 8 1zm3.3 5.3l-4 4a1 1 0 0 1-1.4 0l-2-2a1 1 0 1 1 1.4-1.4L6.6 8.2l3.3-3.3a1 1 0 0 1 1.4 1.4z\"/></svg>";
            case "warning":
            case "caution":
                return "<svg viewBox=\"0 0 16 16\" fill=\"#ed6c02\" width=\"16\" height=\"16\"><path d=\"M8.9 2.4a1 1 0 0 0-1.8 0l-6 10.4A1 1 0 0 0 2 14.3h12a1 1 0 0 0 .9-1.5zM7.2 6h1.6v4H7.2zm0 5h1.6v1.6H7.2z\"/></svg>";
            case "danger":
            case "failure":
            case "bug":
                return "<svg viewBox=\"0 0 16 16\" fill=\"#d32f2f\" width=\"16\" height=\"16\"><path d=\"M8 1a7 7 0 1 0 7 7A7 7 0 0 0 8 1zm3.5 9.1a1 1 0 1 1-1.4 1.4L8 9.4l-2.1 2.1a1 1 0 0 1-1.4-1.4L6.6 8 4.5 5.9a1 1 0 1 1 1.4-1.4L8 6.6l2.1-2.1a1 1 0 0 1 1.4 1.4L9.4 8z\"/></svg>";
            case "important":
                return "<svg viewBox=\"0 0 16 16\" fill=\"#9c27b0\" width=\"16\" height=\"16\"><path d=\"M8 1a7 7 0 1 0 7 7A7 7 0 0 0 8 1zm.8 10H7.2V9.5h1.6zm0-3H7.2V4h1.6z\"/></svg>";
            case "question":
                return "<svg viewBox=\"0 0 16 16\" fill=\"#00897b\" width=\"16\" height=\"16\"><path d=\"M8 1a7 7 0 1 0 7 7A7 7 0 0 0 8 1zm.8 11.5H7.2V10h1.6zm1.7-5.2c-.3.4-.8.8-1.2 1.1-.3.3-.5.7-.5 1.1H7.2c0-.8.3-1.4.9-1.8l.9-.8c.4-.3.6-.7.6-1.1a1.4 1.4 0 1 0-2.8 0H5.2a3 3 0 1 1 6 0c0 .7-.3 1.2-.7 1.5z\"/></svg>";
            default:
                return "<svg viewBox=\"0 0 16 16\" fill=\"#0288d1\" width=\"16\" height=\"16\"><path d=\"M8 1a7 7 0 1 0 7 7A7 7 0 0 0 8 1zm.8 10.5H7.2V6.5h1.6zm0-5.7H7.2V3.8h1.6z\"/></svg>";
        }
    }
}
