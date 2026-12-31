import { useEffect, useMemo, useState, type CSSProperties } from "react";
import type { HighlighterCore } from "shiki/core";
import ResizableBox from "../ResizableBox";
import { CopyButton } from "../toolViews/primitives";
import { normalizeLanguage } from "./language";

type Props = {
    code: string;
    language?: string;
    startLine?: number;
    showLineNumbers?: boolean;
    copyable?: boolean;
    resizable?: boolean;
    frame?: boolean;
    className?: string;
};

let highlighterPromise: Promise<HighlighterCore> | null = null;
const htmlCache = new Map<string, string>();

async function createHighlighter(): Promise<HighlighterCore> {
    const [
        core,
        engine,
        lightTheme,
        darkTheme,
        ...languages
    ] = await Promise.all([
        import("shiki/core"),
        import("shiki/engine/javascript"),
        import("shiki/themes/github-light.mjs"),
        import("shiki/themes/github-dark.mjs"),
        import("shiki/langs/java.mjs"),
        import("shiki/langs/typescript.mjs"),
        import("shiki/langs/tsx.mjs"),
        import("shiki/langs/javascript.mjs"),
        import("shiki/langs/jsx.mjs"),
        import("shiki/langs/json.mjs"),
        import("shiki/langs/bash.mjs"),
        import("shiki/langs/xml.mjs"),
        import("shiki/langs/html.mjs"),
        import("shiki/langs/css.mjs"),
        import("shiki/langs/markdown.mjs"),
        import("shiki/langs/yaml.mjs"),
        import("shiki/langs/properties.mjs"),
        import("shiki/langs/sql.mjs"),
        import("shiki/langs/python.mjs"),
        import("shiki/langs/go.mjs"),
        import("shiki/langs/rust.mjs"),
        import("shiki/langs/diff.mjs"),
    ]);
    return core.createHighlighterCore({
        themes: [lightTheme.default, darkTheme.default],
        langs: languages.map(item => item.default),
        engine: engine.createJavaScriptRegexEngine(),
    });
}

async function highlight(code: string, language: string): Promise<string | null> {
    const key = `${language}\u0000${code}`;
    const cached = htmlCache.get(key);
    if (cached) {
        return cached;
    }
    try {
        if (!highlighterPromise) {
            highlighterPromise = createHighlighter();
        }
        const highlighter = await highlighterPromise;
        const raw = highlighter.codeToHtml(code, {
            lang: language,
            themes: {light: "github-light", dark: "github-dark"},
            defaultColor: false,
        });
        const html = raw.replace(/<\/span>\n(?=<span class="line">)/g, "</span>");
        if (htmlCache.size > 80) {
            const first = htmlCache.keys().next().value;
            if (first) {
                htmlCache.delete(first);
            }
        }
        htmlCache.set(key, html);
        return html;
    } catch {
        return null;
    }
}

export default function ShikiCode({
    code,
    language,
    startLine = 1,
    showLineNumbers = false,
    copyable = false,
    resizable = true,
    frame = true,
    className = "",
}: Props) {
    const [html, setHtml] = useState<string | null>(null);
    const normalized = normalizeLanguage(language);
    const lines = useMemo(() => code.split("\n"), [code]);

    useEffect(() => {
        let cancelled = false;
        setHtml(null);
        if (!normalized || code === "") {
            return;
        }
        void highlight(code, normalized).then(result => {
            if (!cancelled) {
                setHtml(result);
            }
        });
        return () => {
            cancelled = true;
        };
    }, [code, normalized]);

    const style = {
        "--shiki-start": String(Math.max(0, startLine - 1)),
    } as CSSProperties;

    const content = html ? (
        <div
            className="shiki-html"
            dangerouslySetInnerHTML={{__html: html}}
        />
    ) : (
        <div className="shiki-fallback">
            <pre>
                <code>
                    {lines.map((line, index) => (
                        <span key={index} className="line">{line || " "}</span>
                    ))}
                </code>
            </pre>
        </div>
    );

    return (
        <div
            className={`shiki-block ${frame ? "" : "shiki-block-bare"} ${
                showLineNumbers ? "with-line-numbers" : ""
            } relative ${className}`}
            style={style}
        >
            {copyable && (
                <CopyButton
                    text={code}
                    className="absolute right-1.5 top-1.5 z-10 border border-[var(--border)] bg-[var(--bg-surface)]/90 backdrop-blur-sm"
                />
            )}
            {resizable ? (
                <ResizableBox minHeight={36}>
                    {content}
                </ResizableBox>
            ) : content}
        </div>
    );
}
