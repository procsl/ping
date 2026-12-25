import {
    Children,
    isValidElement,
    memo,
    useDeferredValue,
    useEffect,
    useRef,
    useState,
    type ComponentPropsWithoutRef,
    type ReactElement,
    type ReactNode,
} from "react";
import ReactMarkdown, {type Components} from "react-markdown";
import remarkGfm from "remark-gfm";
import {copyText} from "./clipboard";
import {CheckIcon, CopyIcon} from "./icons";
import ShikiCode from "./code/ShikiCode";

const REMARK_PLUGINS = [remarkGfm];

function collectText(node: ReactNode): string {
    if (typeof node === "string" || typeof node === "number") {
        return String(node);
    }
    if (Array.isArray(node)) {
        return node.map(collectText).join("");
    }
    if (isValidElement<{children?: ReactNode}>(node)) {
        return collectText(node.props.children);
    }
    return "";
}

function CodeBlock({children}: ComponentPropsWithoutRef<"pre">) {
    const child = Children.toArray(children).find(isValidElement) as
        ReactElement<{className?: string; children?: ReactNode}> | undefined;
    const language = /language-([\w-]+)/.exec(
        child?.props.className ?? "",
    )?.[1] ?? "text";
    const code = collectText(child?.props.children ?? children);
    const [copied, setCopied] = useState(false);
    const timerRef = useRef<number | null>(null);

    useEffect(() => () => {
        if (timerRef.current !== null) {
            window.clearTimeout(timerRef.current);
        }
    }, []);

    const copy = async () => {
        const done = await copyText(code);
        if (!done) {
            setCopied(false);
            return;
        }
        setCopied(true);
        if (timerRef.current !== null) {
            window.clearTimeout(timerRef.current);
        }
        timerRef.current = window.setTimeout(() => setCopied(false), 1600);
    };

    return (
        <div className="code-block">
            <div className="code-block-header">
                <span className="code-block-language">{language}</span>
                <button
                    type="button"
                    onClick={() => void copy()}
                    aria-label={copied ? "已复制代码" : "复制代码"}
                    title={copied ? "已复制" : "复制代码"}
                    className="code-block-copy"
                >
                    {copied ? (
                        <CheckIcon className="h-3.5 w-3.5"/>
                    ) : (
                        <CopyIcon className="h-3.5 w-3.5"/>
                    )}
                    <span className="hidden sm:inline">{copied ? "已复制" : "复制"}</span>
                </button>
            </div>
            <ShikiCode
                code={code}
                language={language}
                showLineNumbers={false}
                copyable={false}
                resizable={false}
                frame={false}
                className="shiki-markdown"
            />
        </div>
    );
}

const MARKDOWN_COMPONENTS: Components = {
    pre: CodeBlock,
};

const MarkdownRenderer = memo(function MarkdownRenderer({text}: {text: string}) {
    return (
        <ReactMarkdown
            remarkPlugins={REMARK_PLUGINS}
            components={MARKDOWN_COMPONENTS}
        >
            {text}
        </ReactMarkdown>
    );
});

type Props = {
    text: string;
    status: "running" | "complete";
};

function MarkdownText({text, status}: Props) {
    const deferredText = useDeferredValue(text);
    return (
        <div className="markdown-body" data-status={status}>
            <MarkdownRenderer text={deferredText}/>
        </div>
    );
}

export default memo(MarkdownText);
