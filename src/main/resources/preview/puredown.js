// PureDown In-Place Preview Engine
(function() {
    let isUserScrolling = false;
    let scrollTimeout = null;
    let scrollSpyRaf = null;
    let suppressEditorScrollUntil = 0;
    let outlineVisible = false;
    let hasHeadings = false;
    let lastOutlineSignature = '';
    let outlineHeadings = [];
    let activeHeadingId = null;
    let outlineI18n = {
        title: '目录导航',
        collapse: '收起目录',
        expand: '展开目录',
        searchPlaceholder: '搜索标题...',
        empty: '未找到匹配标题',
        resizer: '拖拽调整宽度'
    };

    const OVERLAY_BREAKPOINT = 680;
    const MIN_SIDEBAR_WIDTH = 160;
    const MAX_SIDEBAR_WIDTH = 360;

    function getScrollContainer() {
        return document.getElementById('puredown-main');
    }

    function sendBridgeRequest(request) {
        if (window.cefQuery) {
            window.cefQuery({
                request: request,
                onSuccess: function() {},
                onFailure: function() {}
            });
        }
    }

    function clampWidth(width) {
        const w = parseInt(width, 10);
        if (isNaN(w)) return 224;
        return Math.max(MIN_SIDEBAR_WIDTH, Math.min(MAX_SIDEBAR_WIDTH, w));
    }

    function applySidebarVisibility() {
        const app = document.getElementById('puredown-app');
        const expandBtn = document.getElementById('sidebar-expand-btn');
        if (!app) return;

        const isOverlay = window.innerWidth < OVERLAY_BREAKPOINT;
        app.classList.toggle('sidebar-overlay', isOverlay);
        app.classList.toggle('no-headings', !hasHeadings);
        app.classList.toggle('sidebar-collapsed', !outlineVisible);

        if (expandBtn) {
            expandBtn.style.display = (hasHeadings && !outlineVisible) ? 'inline-flex' : 'none';
        }
    }

    function filterOutline() {
        const listEl = document.getElementById('puredown-outline-list');
        const input = document.getElementById('sidebar-search-input');
        const clearBtn = document.getElementById('sidebar-search-clear');
        if (!listEl) return;

        const query = input ? input.value.trim().toLowerCase() : '';
        if (clearBtn) {
            clearBtn.style.display = query.length > 0 ? 'inline-flex' : 'none';
        }

        const items = listEl.querySelectorAll('.outline-item');
        let visibleCount = 0;
        for (let i = 0; i < items.length; i++) {
            const item = items[i];
            const text = (item.getAttribute('data-search-text') || '').toLowerCase();
            const matched = !query || text.indexOf(query) !== -1;
            item.style.display = matched ? '' : 'none';
            if (matched) visibleCount++;
        }

        let emptyEl = listEl.querySelector('.outline-empty');
        if (hasHeadings && visibleCount === 0 && query.length > 0) {
            if (!emptyEl) {
                emptyEl = document.createElement('div');
                emptyEl.className = 'outline-empty';
                listEl.appendChild(emptyEl);
            }
            emptyEl.textContent = outlineI18n.empty;
            emptyEl.style.display = '';
        } else if (emptyEl) {
            emptyEl.style.display = 'none';
        }
    }

    function setActiveOutlineItem(headingId) {
        if (!headingId || activeHeadingId === headingId) return;
        activeHeadingId = headingId;

        const listEl = document.getElementById('puredown-outline-list');
        if (!listEl) return;

        const items = listEl.querySelectorAll('.outline-item');
        let activeBtn = null;
        for (let i = 0; i < items.length; i++) {
            const item = items[i];
            const isMatch = item.getAttribute('data-target-id') === headingId;
            item.classList.toggle('active', isMatch);
            if (isMatch) activeBtn = item;
        }

        if (activeBtn && activeBtn.style.display !== 'none') {
            const listRect = listEl.getBoundingClientRect();
            const btnRect = activeBtn.getBoundingClientRect();
            if (btnRect.top < listRect.top || btnRect.bottom > listRect.bottom) {
                activeBtn.scrollIntoView({ block: 'nearest' });
            }
        }
    }

    function updateScrollSpy() {
        if (!outlineHeadings.length) return;
        const main = getScrollContainer();
        if (!main) return;

        const mainRect = main.getBoundingClientRect();
        const atTop = main.scrollTop <= 8;
        const atBottom = main.scrollTop + main.clientHeight >= main.scrollHeight - 4;

        let chosenId = outlineHeadings[0].id;
        if (atBottom) {
            chosenId = outlineHeadings[outlineHeadings.length - 1].id;
        } else if (!atTop) {
            const threshold = 36;
            for (let i = 0; i < outlineHeadings.length; i++) {
                const elem = document.getElementById(outlineHeadings[i].id);
                if (!elem) continue;
                const relTop = elem.getBoundingClientRect().top - mainRect.top;
                if (relTop <= threshold) {
                    chosenId = outlineHeadings[i].id;
                } else {
                    break;
                }
            }
        }

        setActiveOutlineItem(chosenId);
    }

    function scheduleScrollSpy() {
        if (scrollSpyRaf !== null) return;
        scrollSpyRaf = window.requestAnimationFrame(function() {
            scrollSpyRaf = null;
            updateScrollSpy();
        });
    }

    function rebuildOutline() {
        const container = document.getElementById('puredown-content');
        const listEl = document.getElementById('puredown-outline-list');
        const searchWrap = document.getElementById('sidebar-search-wrap');
        const searchInput = document.getElementById('sidebar-search-input');
        if (!container || !listEl) return;

        const headingNodes = container.querySelectorAll('h1, h2, h3, h4, h5, h6');
        const headings = [];
        for (let i = 0; i < headingNodes.length; i++) {
            const node = headingNodes[i];
            if (node.closest('.footnotes-section') || node.closest('.in-doc-toc')) continue;
            if (!node.id) {
                node.id = 'pd-h-' + i;
            }
            const level = parseInt(node.tagName.substring(1), 10) || 1;
            const text = (node.textContent || '').trim();
            const lineAttr = node.getAttribute('data-source-line');
            const line = lineAttr !== null ? parseInt(lineAttr, 10) : -1;
            headings.push({
                id: node.id,
                level: level,
                text: text,
                line: isNaN(line) ? -1 : line
            });
        }

        outlineHeadings = headings;
        hasHeadings = headings.length > 0;

        if (searchWrap) {
            const hasQuery = searchInput && searchInput.value.trim().length > 0;
            searchWrap.style.display = (headings.length >= 6 || hasQuery) ? '' : 'none';
        }

        const signature = headings.map(function(h) {
            return h.level + ':' + h.id + ':' + h.line + ':' + h.text;
        }).join('\n');

        if (signature !== lastOutlineSignature) {
            lastOutlineSignature = signature;
            activeHeadingId = null;

            const frag = document.createDocumentFragment();
            if (headings.length > 0) {
                let minLevel = 6;
                for (let i = 0; i < headings.length; i++) {
                    if (headings[i].level < minLevel) minLevel = headings[i].level;
                }
                for (let i = 0; i < headings.length; i++) {
                    const h = headings[i];
                    const btn = document.createElement('button');
                    btn.type = 'button';
                    btn.className = 'outline-item' + (h.level === minLevel ? ' level-0' : '');
                    btn.style.paddingLeft = (10 + Math.max(0, h.level - minLevel) * 12) + 'px';
                    btn.textContent = h.text;
                    btn.title = h.text;
                    btn.setAttribute('data-target-id', h.id);
                    btn.setAttribute('data-source-line', String(h.line));
                    btn.setAttribute('data-search-text', h.text);
                    frag.appendChild(btn);
                }
            }
            listEl.innerHTML = '';
            listEl.appendChild(frag);
            filterOutline();
        }

        applySidebarVisibility();
        scheduleScrollSpy();
    }

    window.setOutlineVisible = function(visible) {
        outlineVisible = !!visible;
        applySidebarVisibility();
        if (outlineVisible) {
            scheduleScrollSpy();
        }
    };

    window.setOutlineWidth = function(width) {
        const clamped = clampWidth(width);
        document.documentElement.style.setProperty('--pd-sidebar-width', clamped + 'px');
    };

    window.setOutlineI18n = function(labels) {
        if (!labels || typeof labels !== 'object') return;
        outlineI18n = Object.assign({}, outlineI18n, labels);

        const titleEl = document.getElementById('sidebar-title');
        const collapseBtn = document.getElementById('sidebar-collapse-btn');
        const expandBtn = document.getElementById('sidebar-expand-btn');
        const searchInput = document.getElementById('sidebar-search-input');
        const resizer = document.getElementById('sidebar-resizer');
        const emptyEl = document.querySelector('#puredown-outline-list .outline-empty');

        if (titleEl && outlineI18n.title) titleEl.textContent = outlineI18n.title;
        if (collapseBtn && outlineI18n.collapse) collapseBtn.title = outlineI18n.collapse;
        if (expandBtn && outlineI18n.expand) expandBtn.title = outlineI18n.expand;
        if (searchInput && outlineI18n.searchPlaceholder) searchInput.placeholder = outlineI18n.searchPlaceholder;
        if (resizer && outlineI18n.resizer) resizer.title = outlineI18n.resizer;
        if (emptyEl && outlineI18n.empty) emptyEl.textContent = outlineI18n.empty;
    };

    // Lightbox modal creation
    function ensureLightbox() {
        let lightbox = document.getElementById('lightbox-modal');
        if (!lightbox) {
            lightbox = document.createElement('div');
            lightbox.id = 'lightbox-modal';
            lightbox.className = 'lightbox-modal';
            lightbox.innerHTML = '<img id="lightbox-img" src="" alt="Enlarged preview" />';
            lightbox.addEventListener('click', function() {
                lightbox.classList.remove('active');
            });
            document.body.appendChild(lightbox);

            document.addEventListener('keydown', function(e) {
                if (e.key === 'Escape') {
                    lightbox.classList.remove('active');
                }
            });
        }
        return lightbox;
    }

    window.openLightbox = function(img) {
        const modal = ensureLightbox();
        const modalImg = document.getElementById('lightbox-img');
        if (modal && modalImg && img) {
            modalImg.src = img.src;
            modal.classList.add('active');
        }
    };

    window.copyCode = function(button) {
        const codeWrapper = button.closest('.code-block-wrapper');
        if (!codeWrapper) return;
        const codeElem = codeWrapper.querySelector('pre code');
        if (!codeElem) return;

        const text = codeElem.innerText;
        navigator.clipboard.writeText(text).then(function() {
            const originalText = button.innerHTML;
            const isEnglish = originalText.indexOf('Copy') !== -1;
            button.innerHTML = isEnglish ? '✅ Copied' : '✅ 已复制';
            button.style.borderColor = '#2e7d32';
            setTimeout(function() {
                button.innerHTML = originalText;
                button.style.borderColor = '';
            }, 2000);
        }).catch(function(err) {
            console.error('Copy failed:', err);
        });
    };

    window.executeCode = function(button) {
        const codeWrapper = button.closest('.code-block-wrapper');
        if (!codeWrapper) return;
        const codeElem = codeWrapper.querySelector('pre code');
        if (!codeElem) return;

        const rawCode = codeElem.innerText.trim();
        if (!rawCode) return;

        const originalText = button.innerHTML;
        const isEnglish = originalText.indexOf('Run') !== -1;
        button.innerHTML = isEnglish ? '⏳ Running...' : '⏳ 执行中...';
        button.disabled = true;

        function resetBtn() {
            setTimeout(function() {
                button.innerHTML = originalText;
                button.disabled = false;
            }, 1000);
        }

        if (window.pureDownBridge && window.pureDownBridge.executeCommand) {
            window.pureDownBridge.executeCommand(rawCode);
            resetBtn();
        } else if (window.cefQuery) {
            window.cefQuery({
                request: 'executeCommand:' + encodeURIComponent(rawCode),
                onSuccess: function() {
                    resetBtn();
                },
                onFailure: function() {
                    resetBtn();
                }
            });
        } else {
            resetBtn();
        }
    };

    window.updateContent = function(html) {
        const container = document.getElementById('puredown-content');
        if (!container) return;

        const main = getScrollContainer();
        const scrollTop = main ? main.scrollTop : window.scrollY;
        
        container.innerHTML = html;

        // Run syntax highlighting if hljs exists
        if (window.hljs) {
            try {
                container.querySelectorAll('pre code').forEach(function(el) {
                    hljs.highlightElement(el);
                });
            } catch (e) {
                console.warn('Highlight.js error:', e);
            }
        }

        // Initialize Mermaid diagrams if any
        if (window.mermaid) {
            try {
                const isDark = document.body.classList.contains('theme-dark');
                mermaid.initialize({
                    startOnLoad: false,
                    theme: isDark ? 'dark' : 'default',
                    securityLevel: 'loose'
                });
                const mermaidNodes = container.querySelectorAll('.mermaid');
                if (mermaidNodes.length > 0) {
                    if (typeof mermaid.run === 'function') {
                        mermaid.run({ nodes: mermaidNodes });
                    } else if (typeof mermaid.init === 'function') {
                        mermaid.init(undefined, mermaidNodes);
                    }
                }
            } catch (e) {
                console.warn('Mermaid rendering error:', e);
            }
        }

        // Initialize KaTeX math formulas if available
        if (window.katex) {
            try {
                container.querySelectorAll('.katex-display').forEach(function(el) {
                    const formula = el.getAttribute('data-math') || el.textContent.replace(/^\$\$|\$\$$/g, '').trim();
                    try {
                        el.innerHTML = katex.renderToString(formula, { displayMode: true, throwOnError: false });
                    } catch (err) {
                        console.warn('KaTeX display error:', err);
                    }
                });
                container.querySelectorAll('.katex-inline').forEach(function(el) {
                    const formula = el.getAttribute('data-math') || el.textContent.replace(/^\$|\$$/g, '').trim();
                    try {
                        el.innerHTML = katex.renderToString(formula, { displayMode: false, throwOnError: false });
                    } catch (err) {
                        console.warn('KaTeX inline error:', err);
                    }
                });
            } catch (e) {
                console.warn('KaTeX rendering error:', e);
            }
        }

        // Restore scroll position
        if (main) {
            main.scrollTop = scrollTop;
        } else {
            window.scrollTo(0, scrollTop);
        }

        rebuildOutline();
    };

    window.setTheme = function(isDark) {
        if (isDark) {
            document.body.classList.add('theme-dark');
        } else {
            document.body.classList.remove('theme-dark');
        }
    };

    window.scrollToLine = function(targetLine) {
        if (isUserScrolling || Date.now() < suppressEditorScrollUntil) return;

        // Find the element with closest data-source-line <= targetLine
        const elements = document.querySelectorAll('#puredown-content [data-source-line]');
        let bestElem = null;
        let bestLine = -1;

        for (let i = 0; i < elements.length; i++) {
            const line = parseInt(elements[i].getAttribute('data-source-line'), 10);
            if (line <= targetLine && line > bestLine) {
                bestLine = line;
                bestElem = elements[i];
            }
        }

        if (bestElem) {
            bestElem.scrollIntoView({ behavior: 'smooth', block: 'start' });
        } else if (targetLine === 0) {
            const main = getScrollContainer();
            if (main) {
                main.scrollTo({ top: 0, behavior: 'smooth' });
            } else {
                window.scrollTo({ top: 0, behavior: 'smooth' });
            }
        }
    };

    // Listen for user clicks on outline items, checkboxes and wikilinks
    document.addEventListener('click', function(e) {
        const target = e.target;

        // Handle outline navigation item clicks
        const outlineBtn = target.closest && target.closest('.outline-item');
        if (outlineBtn) {
            e.preventDefault();
            const targetId = outlineBtn.getAttribute('data-target-id');
            const lineStr = outlineBtn.getAttribute('data-source-line');
            const line = lineStr !== null ? parseInt(lineStr, 10) : -1;
            const targetElem = targetId ? document.getElementById(targetId) : null;

            suppressEditorScrollUntil = Date.now() + 650;

            if (targetElem) {
                targetElem.scrollIntoView({ behavior: 'smooth', block: 'start' });
                targetElem.classList.remove('target-flash');
                void targetElem.offsetWidth;
                targetElem.classList.add('target-flash');
                setActiveOutlineItem(targetId);
            }

            if (!isNaN(line) && line >= 0) {
                sendBridgeRequest('jumpToLine:' + line);
            }

            const app = document.getElementById('puredown-app');
            if (app && app.classList.contains('sidebar-overlay')) {
                outlineVisible = false;
                applySidebarVisibility();
                sendBridgeRequest('outlineToggled:false');
            }
            return;
        }

        // Handle task-list checkbox clicks
        if (target && target.type === 'checkbox' && target.hasAttribute('data-source-line')) {
            const line = parseInt(target.getAttribute('data-source-line'), 10);
            const checked = target.checked;
            if (window.pureDownBridge && window.pureDownBridge.toggleCheckbox) {
                window.pureDownBridge.toggleCheckbox(line, checked);
            } else if (window.cefQuery) {
                window.cefQuery({
                    request: 'toggleCheckbox:' + line + ':' + checked,
                    onSuccess: function() {},
                    onFailure: function() {}
                });
            }
        }

        // Handle WikiLinks [[...]]
        const link = target.closest('a.wikilink');
        if (link) {
            e.preventDefault();
            const targetNote = link.getAttribute('data-target-note');
            if (window.pureDownBridge && window.pureDownBridge.openWikiLink) {
                window.pureDownBridge.openWikiLink(targetNote);
            } else if (window.cefQuery) {
                window.cefQuery({
                    request: 'openWikiLink:' + targetNote,
                    onSuccess: function() {},
                    onFailure: function() {}
                });
            }
            return;
        }

        // Handle internal anchors (Footnotes, TOC, etc.)
        const anchor = target.closest('a[href^="#"]');
        if (anchor) {
            const href = anchor.getAttribute('href');
            if (href && href.length > 1) {
                const targetId = href.substring(1);
                const targetElem = document.getElementById(targetId) || document.querySelector(href);
                if (targetElem) {
                    e.preventDefault();
                    targetElem.scrollIntoView({ behavior: 'smooth', block: 'center' });
                    targetElem.classList.remove('target-flash');
                    void targetElem.offsetWidth; // trigger reflow
                    targetElem.classList.add('target-flash');
                }
            }
        }
    });

    function bindSidebarEvents() {
        const collapseBtn = document.getElementById('sidebar-collapse-btn');
        const expandBtn = document.getElementById('sidebar-expand-btn');
        const backdrop = document.getElementById('sidebar-backdrop');
        const searchInput = document.getElementById('sidebar-search-input');
        const searchClear = document.getElementById('sidebar-search-clear');
        const resizer = document.getElementById('sidebar-resizer');
        const sidebar = document.getElementById('puredown-sidebar');
        const main = getScrollContainer();

        function toggleOutline(visible) {
            outlineVisible = !!visible;
            applySidebarVisibility();
            sendBridgeRequest('outlineToggled:' + (outlineVisible ? 'true' : 'false'));
            if (outlineVisible) scheduleScrollSpy();
        }

        if (collapseBtn) {
            collapseBtn.addEventListener('click', function() { toggleOutline(false); });
        }
        if (expandBtn) {
            expandBtn.addEventListener('click', function() { toggleOutline(true); });
        }
        if (backdrop) {
            backdrop.addEventListener('click', function() { toggleOutline(false); });
        }
        if (searchInput) {
            searchInput.addEventListener('input', filterOutline);
        }
        if (searchClear && searchInput) {
            searchClear.addEventListener('click', function() {
                searchInput.value = '';
                filterOutline();
                searchInput.focus();
            });
        }

        // Resizable sidebar width
        if (resizer && sidebar) {
            let isResizing = false;
            resizer.addEventListener('mousedown', function(e) {
                e.preventDefault();
                isResizing = true;
                document.body.classList.add('resizing-sidebar');
            });

            document.addEventListener('mousemove', function(e) {
                if (!isResizing) return;
                const width = clampWidth(e.clientX);
                document.documentElement.style.setProperty('--pd-sidebar-width', width + 'px');
            });

            document.addEventListener('mouseup', function() {
                if (!isResizing) return;
                isResizing = false;
                document.body.classList.remove('resizing-sidebar');
                const computed = parseInt(sidebar.getBoundingClientRect().width, 10);
                if (!isNaN(computed)) {
                    sendBridgeRequest('outlineWidth:' + clampWidth(computed));
                }
            });
        }

        // Detect user scroll & update ScrollSpy
        const scrollTarget = main || window;
        scrollTarget.addEventListener('scroll', function() {
            isUserScrolling = true;
            clearTimeout(scrollTimeout);
            scrollTimeout = setTimeout(function() {
                isUserScrolling = false;
            }, 150);
            scheduleScrollSpy();
        }, { passive: true });

        window.addEventListener('resize', function() {
            applySidebarVisibility();
            scheduleScrollSpy();
        });
    }

    document.addEventListener('DOMContentLoaded', function() {
        ensureLightbox();
        bindSidebarEvents();
        applySidebarVisibility();
    });

})();
