package com.puredown.preview;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.Project;
import com.intellij.ui.JBColor;
import com.intellij.ui.jcef.JBCefApp;
import com.intellij.ui.jcef.JBCefBrowser;
import com.intellij.ui.jcef.JBCefBrowserBase;
import com.intellij.ui.jcef.JBCefJSQuery;
import com.intellij.util.ui.UIUtil;
import com.puredown.i18n.PureDownI18n;
import com.puredown.obsidian.PureDownWikiLinkResolver;
import org.cef.browser.CefBrowser;
import org.cef.browser.CefFrame;
import org.cef.handler.CefLoadHandlerAdapter;

import javax.swing.*;
import java.awt.*;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

public class PureDownJBCefPreview implements Disposable {

    private final Project project;
    private final Document document;
    private final JPanel rootPanel = new JPanel(new BorderLayout());

    private JBCefBrowser jbCefBrowser;
    private JEditorPane fallbackPane;
    private boolean isBrowserLoaded = false;
    private String pendingMarkdown = null;
    private boolean outlineVisible = false;
    private int outlineWidth = 224;
    private IntConsumer jumpToLineHandler;
    private Consumer<Boolean> outlineToggleHandler;
    private IntConsumer outlineWidthHandler;

    public PureDownJBCefPreview(Project project, Document document, Disposable parentDisposable) {
        this.project = project;
        this.document = document;

        boolean jcefSupported = false;
        try {
            jcefSupported = JBCefApp.isSupported();
        } catch (Throwable ignored) {}

        if (jcefSupported) {
            try {
                JBCefBrowser browser = new JBCefBrowser();
                this.jbCefBrowser = browser;

                JBCefJSQuery jsQuery = JBCefJSQuery.create((JBCefBrowserBase) browser);
                jsQuery.addHandler(request -> {
                    handleJsRequest(request);
                    return null;
                });

                browser.getJBCefClient().addLoadHandler(new CefLoadHandlerAdapter() {
                    @Override
                    public void onLoadEnd(CefBrowser b, CefFrame frame, int httpStatusCode) {
                        isBrowserLoaded = true;
                        String injectBridgeJs = "window.cefQuery = function(obj) {" +
                                jsQuery.inject("obj.request") + "};\n" +
                                "window.setTheme(" + !JBColor.isBright() + ");\n" +
                                "if (window.setOutlineWidth) window.setOutlineWidth(" + outlineWidth + ");\n" +
                                buildOutlineI18nJs() + "\n" +
                                "if (window.setOutlineVisible) window.setOutlineVisible(" + outlineVisible + ");";
                        browser.getCefBrowser().executeJavaScript(injectBridgeJs, browser.getCefBrowser().getURL(), 0);

                        if (pendingMarkdown != null) {
                            renderMarkdown(pendingMarkdown);
                            pendingMarkdown = null;
                        }
                    }
                }, browser.getCefBrowser());

                loadTemplate(browser);
                rootPanel.add(browser.getComponent(), BorderLayout.CENTER);
            } catch (Throwable t) {
                initFallback();
            }
        } else {
            initFallback();
        }
    }

    private void initFallback() {
        fallbackPane = new JEditorPane();
        fallbackPane.setEditable(false);
        fallbackPane.setContentType("text/html");
        rootPanel.add(new JScrollPane(fallbackPane), BorderLayout.CENTER);
    }

    public JComponent getComponent() {
        return rootPanel;
    }

    private void loadTemplate(JBCefBrowser browser) {
        File indexFile = PureDownPreviewAssets.getIndexHtmlFile();
        if (indexFile != null && indexFile.exists()) {
            browser.loadURL(indexFile.toURI().toString());
            return;
        }

        // Fallback in-memory HTML if extraction failed
        String html = readResource("/preview/index.html");
        String css = readResource("/preview/puredown.css");
        String katexCss = readResource("/preview/vendor/katex.min.css");
        String ghCss = readResource("/preview/vendor/github.min.css");
        String katexJs = readResource("/preview/vendor/katex.min.js");
        String hlJs = readResource("/preview/vendor/highlight.min.js");
        String mermaidJs = readResource("/preview/vendor/mermaid.min.js");
        String js = readResource("/preview/puredown.js");

        StringBuilder fullCss = new StringBuilder();
        if (!katexCss.isEmpty()) fullCss.append(katexCss).append("\n");
        if (!ghCss.isEmpty()) fullCss.append(ghCss).append("\n");
        if (!css.isEmpty()) fullCss.append(css).append("\n");

        StringBuilder fullJs = new StringBuilder();
        if (!katexJs.isEmpty()) fullJs.append(katexJs).append("\n");
        if (!hlJs.isEmpty()) fullJs.append(hlJs).append("\n");
        if (!mermaidJs.isEmpty()) fullJs.append(mermaidJs).append("\n");
        if (!js.isEmpty()) fullJs.append(js).append("\n");

        String fullHtml = html.replace("<link rel=\"stylesheet\" href=\"vendor/katex.min.css\">", "")
                .replace("<link rel=\"stylesheet\" href=\"vendor/github.min.css\">", "")
                .replace("<link rel=\"stylesheet\" href=\"puredown.css\">", "<style>" + fullCss + "</style>")
                .replace("<script src=\"vendor/katex.min.js\"></script>", "")
                .replace("<script src=\"vendor/highlight.min.js\"></script>", "")
                .replace("<script src=\"vendor/mermaid.min.js\"></script>", "")
                .replace("<script src=\"puredown.js\"></script>", "<script>" + fullJs + "</script>");

        browser.loadHTML(fullHtml);
    }

    private String readResource(String path) {
        try (InputStream stream = getClass().getResourceAsStream(path)) {
            if (stream != null) {
                return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            }
        } catch (Exception ignored) {}
        return "";
    }

    public void renderMarkdown(String markdown) {
        String htmlContent = PureDownHtmlGenerator.generateHtml(markdown);

        if (jbCefBrowser != null) {
            if (!isBrowserLoaded) {
                pendingMarkdown = markdown;
                return;
            }

            boolean isDark = !JBColor.isBright();
            String escapedJson = jsonEncode(htmlContent);
            String js = "if (window.setTheme) window.setTheme(" + isDark + ");\n" +
                    "if (window.updateContent) window.updateContent(" + escapedJson + ");";

            jbCefBrowser.getCefBrowser().executeJavaScript(js, jbCefBrowser.getCefBrowser().getURL(), 0);
        } else if (fallbackPane != null) {
            boolean isDark = !JBColor.isBright();
            String bg = isDark ? "#1e1f22" : "#ffffff";
            String fg = isDark ? "#bcbec4" : "#24292f";
            String fallbackHtml = "<html><body style='background-color:" + bg + "; color:" + fg + "; font-family:sans-serif; padding:16px;'>" + htmlContent + "</body></html>";
            fallbackPane.setText(fallbackHtml);
        }
    }

    public void scrollToLine(int line) {
        if (jbCefBrowser != null && isBrowserLoaded) {
            jbCefBrowser.getCefBrowser().executeJavaScript("window.scrollToLine(" + line + ");", "", 0);
        }
    }

    public void setJumpToLineHandler(IntConsumer handler) {
        this.jumpToLineHandler = handler;
    }

    public void setOutlineToggleHandler(Consumer<Boolean> handler) {
        this.outlineToggleHandler = handler;
    }

    public void setOutlineWidthHandler(IntConsumer handler) {
        this.outlineWidthHandler = handler;
    }

    public void setOutlineVisible(boolean visible) {
        this.outlineVisible = visible;
        if (jbCefBrowser != null && isBrowserLoaded) {
            jbCefBrowser.getCefBrowser().executeJavaScript(
                    "if (window.setOutlineVisible) window.setOutlineVisible(" + visible + ");",
                    jbCefBrowser.getCefBrowser().getURL(),
                    0
            );
        }
    }

    public void setOutlineWidth(int width) {
        this.outlineWidth = Math.max(160, Math.min(360, width));
        if (jbCefBrowser != null && isBrowserLoaded) {
            jbCefBrowser.getCefBrowser().executeJavaScript(
                    "if (window.setOutlineWidth) window.setOutlineWidth(" + this.outlineWidth + ");",
                    jbCefBrowser.getCefBrowser().getURL(),
                    0
            );
        }
    }

    public void updateI18n() {
        if (jbCefBrowser != null && isBrowserLoaded) {
            jbCefBrowser.getCefBrowser().executeJavaScript(
                    buildOutlineI18nJs(),
                    jbCefBrowser.getCefBrowser().getURL(),
                    0
            );
        }
    }

    private String buildOutlineI18nJs() {
        return "if (window.setOutlineI18n) window.setOutlineI18n({" +
                "title:" + jsonEncode(PureDownI18n.message("目录导航", "Outline")) + "," +
                "collapse:" + jsonEncode(PureDownI18n.message("收起目录", "Collapse outline")) + "," +
                "expand:" + jsonEncode(PureDownI18n.message("展开目录", "Expand outline")) + "," +
                "searchPlaceholder:" + jsonEncode(PureDownI18n.message("搜索标题...", "Filter headings...")) + "," +
                "empty:" + jsonEncode(PureDownI18n.message("未找到匹配标题", "No matching headings")) + "," +
                "resizer:" + jsonEncode(PureDownI18n.message("拖拽调整宽度", "Drag to resize")) +
                "});";
    }

    private void handleJsRequest(String request) {
        if (request == null) return;
        if (request.startsWith("toggleCheckbox:")) {
            String[] parts = request.split(":");
            if (parts.length >= 3) {
                try {
                    int lineNum = Integer.parseInt(parts[1]);
                    boolean checked = Boolean.parseBoolean(parts[2]);
                    toggleCheckboxInDocument(lineNum, checked);
                } catch (NumberFormatException ignored) {}
            }
        } else if (request.startsWith("openWikiLink:")) {
            String targetNote = request.substring("openWikiLink:".length()).trim();
            if (!targetNote.isEmpty()) {
                PureDownWikiLinkResolver.openNote(project, targetNote);
            }
        } else if (request.startsWith("executeCommand:")) {
            String encoded = request.substring("executeCommand:".length()).trim();
            try {
                String cmd = java.net.URLDecoder.decode(encoded, StandardCharsets.UTF_8);
                com.puredown.runner.PureDownCommandRunner.runCommand(project, cmd);
            } catch (Exception ignored) {}
        } else if (request.startsWith("jumpToLine:")) {
            String lineStr = request.substring("jumpToLine:".length()).trim();
            try {
                int line = Integer.parseInt(lineStr);
                IntConsumer handler = this.jumpToLineHandler;
                if (handler != null) {
                    SwingUtilities.invokeLater(() -> handler.accept(line));
                }
            } catch (NumberFormatException ignored) {}
        } else if (request.startsWith("outlineToggled:")) {
            String val = request.substring("outlineToggled:".length()).trim();
            boolean visible = Boolean.parseBoolean(val);
            this.outlineVisible = visible;
            Consumer<Boolean> handler = this.outlineToggleHandler;
            if (handler != null) {
                SwingUtilities.invokeLater(() -> handler.accept(visible));
            }
        } else if (request.startsWith("outlineWidth:")) {
            String widthStr = request.substring("outlineWidth:".length()).trim();
            try {
                int width = Math.max(160, Math.min(360, Integer.parseInt(widthStr)));
                this.outlineWidth = width;
                IntConsumer handler = this.outlineWidthHandler;
                if (handler != null) {
                    SwingUtilities.invokeLater(() -> handler.accept(width));
                }
            } catch (NumberFormatException ignored) {}
        }
    }

    private void toggleCheckboxInDocument(int lineNum, boolean checked) {
        if (lineNum < 0 || lineNum >= document.getLineCount()) return;
        int start = document.getLineStartOffset(lineNum);
        int end = document.getLineEndOffset(lineNum);
        String lineText = document.getCharsSequence().subSequence(start, end).toString();

        String newText = null;
        if (checked && lineText.contains("- [ ]")) {
            newText = lineText.replaceFirst("- \\[ \\]", "- [x]");
        } else if (!checked && lineText.contains("- [x]")) {
            newText = lineText.replaceFirst("- \\[x\\]", "- [ ]");
        } else if (!checked && lineText.contains("- [X]")) {
            newText = lineText.replaceFirst("- \\[X\\]", "- [ ]");
        }

        if (newText != null) {
            final String replacement = newText;
            WriteCommandAction.runWriteCommandAction(project, "Toggle Task Checkbox", null, () -> {
                document.replaceString(start, end, replacement);
            });
        }
    }

    private String jsonEncode(String str) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < str.length(); i++) {
            char c = str.charAt(i);
            switch (c) {
                case '\\': sb.append("\\\\"); break;
                case '"': sb.append("\\\""); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                    break;
            }
        }
        sb.append("\"");
        return sb.toString();
    }

    @Override
    public void dispose() {
        if (jbCefBrowser != null) {
            jbCefBrowser.dispose();
            jbCefBrowser = null;
        }
    }
}
