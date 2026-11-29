/**
 * Markdown 正文渲染（2026-11-29）：
 * - GFM（表格、任务列表、删除线）—— remark-gfm
 * - 代码高亮 —— rehype-highlight（hljs class，主题样式见 styles.css 的 .hljs-* 规则）
 * - Mermaid 流程图 —— 代码块 ```mermaid 经 mermaid.render() 渲染成 SVG
 *
 * 设计：流式期间防抖 80ms（避免每帧重复解析/重排），终态立即渲染；
 * 全部内容是 React 元素（非 dangerouslySetInnerHTML），mermaid SVG 来自 mermaid.render
 * （strict 安全级别，HTML 标签编码、点击禁用）。
 */

import { useEffect, useMemo, useRef, useState } from "react";
import ReactMarkdown from "react-markdown";
import remarkGfm from "remark-gfm";
import rehypeHighlight from "rehype-highlight";
import mermaid from "mermaid";
import type { Components } from "react-markdown";

// mermaid 单例初始化（strict：不信任的模型输出里禁用 HTML/点击）
let mermaidReady = false;
function ensureMermaid() {
  if (!mermaidReady) {
    mermaid.initialize({
      startOnLoad: false,
      securityLevel: "strict",
      theme: "base",
      themeVariables: {
        primaryColor: "#eef4ff",
        primaryTextColor: "#201d1d",
        primaryBorderColor: "#007aff",
        lineColor: "#6f6c6c",
        fontSize: "13px",
      },
    });
    mermaidReady = true;
  }
}

/** 单个 Mermaid 图：异步渲染 SVG，失败时回退显示源码 */
function MermaidBlock({ code }: { code: string }) {
  const [svg, setSvg] = useState<string | null>(null);
  const [failed, setFailed] = useState(false);
  const seq = useRef(0);

  useEffect(() => {
    let cancelled = false;
    const id = `mmd-${Date.now()}-${seq.current++}`;
    ensureMermaid();
    mermaid
      .render(id, code)
      .then(({ svg }) => {
        if (!cancelled) {
          setSvg(svg);
          setFailed(false);
        }
      })
      .catch(() => {
        if (!cancelled) {
          setFailed(true);
          setSvg(null);
        }
      });
    return () => {
      cancelled = true;
    };
  }, [code]);

  if (svg) {
    return (
      <div
        className="my-3 overflow-x-auto rounded-lg border border-[#e5e2e0] bg-[#f8f7f7] p-3"
        // mermaid.render 生成的 SVG（strict 安全级别）
        dangerouslySetInnerHTML={{ __html: svg }}
      />
    );
  }
  return (
    <pre className="my-2 overflow-x-auto rounded-lg bg-[#f0efef] p-3 text-xs text-[#6f6c6c]">
      {failed ? `\`\`\`mermaid（渲染失败）\n${code}` : `\`\`\`mermaid\n${code}`}
    </pre>
  );
}

const components: Components = {
  // 代码块：mermaid → 图；其它交 rehype-highlight 加 hljs class
  code({ className, children, ...props }) {
    const match = /language-mermaid/.test(className ?? "");
    const text = String(children).replace(/\n$/, "");
    if (match) return <MermaidBlock code={text} />;
    return (
      <code className={className} {...props}>
        {children}
      </code>
    );
  },
  pre({ children }) {
    return (
      <pre className="my-2 overflow-x-auto rounded-lg bg-[#f0efef] p-3 text-xs leading-5 text-[#201d1d]">
        {children}
      </pre>
    );
  },
  a({ href, children }) {
    return (
      <a
        href={href}
        target="_blank"
        rel="noreferrer"
        className="text-[#007aff] underline"
      >
        {children}
      </a>
    );
  },
};

/** 流式防抖值：输出中每帧变化，80ms 内连续变化只取最后一次 */
function useDebounced(value: string, delay: number, active: boolean): string {
  const [v, setV] = useState(value);
  useEffect(() => {
    if (!active) {
      setV(value);
      return;
    }
    const t = window.setTimeout(() => setV(value), delay);
    return () => window.clearTimeout(t);
  }, [value, delay, active]);
  return active ? v : value;
}

type Props = { text: string; running: boolean };

export default function MarkdownContent({ text, running }: Props) {
  const value = useDebounced(text, 80, running);
  const rendered = useMemo(
    () => (
      <ReactMarkdown
        remarkPlugins={[remarkGfm]}
        rehypePlugins={[rehypeHighlight]}
        components={components}
      >
        {value}
      </ReactMarkdown>
    ),
    [value],
  );
  return (
    <div className="markdown-body break-words text-base leading-7 text-[#111111]">
      {rendered}
      {running && <span className="caret ml-0.5" />}
    </div>
  );
}
