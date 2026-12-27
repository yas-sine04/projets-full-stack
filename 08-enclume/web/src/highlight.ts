import hljs from "highlight.js/lib/core";
import bash from "highlight.js/lib/languages/bash";
import css from "highlight.js/lib/languages/css";
import dockerfile from "highlight.js/lib/languages/dockerfile";
import go from "highlight.js/lib/languages/go";
import java from "highlight.js/lib/languages/java";
import javascript from "highlight.js/lib/languages/javascript";
import json from "highlight.js/lib/languages/json";
import markdown from "highlight.js/lib/languages/markdown";
import python from "highlight.js/lib/languages/python";
import rust from "highlight.js/lib/languages/rust";
import sql from "highlight.js/lib/languages/sql";
import typescript from "highlight.js/lib/languages/typescript";
import xml from "highlight.js/lib/languages/xml";
import yaml from "highlight.js/lib/languages/yaml";

for (const [name, language] of Object.entries({ bash, css, dockerfile, go, java, javascript, json, markdown, python, rust, sql, typescript, xml, yaml })) hljs.registerLanguage(name, language);
const EXTENSIONS: Record<string, string> = { sh: "bash", css: "css", go: "go", java: "java", js: "javascript", jsx: "javascript", mjs: "javascript", json: "json", md: "markdown", py: "python", rs: "rust", sql: "sql", ts: "typescript", tsx: "typescript", html: "xml", xml: "xml", svg: "xml", yml: "yaml", yaml: "yaml" };

export function languageOf(path: string): string | undefined {
  const name = path.split("/").at(-1)!.toLowerCase();
  return name === "dockerfile" ? "dockerfile" : EXTENSIONS[name.split(".").at(-1)!];
}

const escape = (text: string) => text.replace(/[&<>]/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;" })[c]!);

/** Au-delà, la coloration ralentirait la page plus qu'elle n'aide. */
const MAX = 200_000;

/** Une chaîne HTML par ligne. Le texte est toujours échappé, par la bibliothèque ou ici. */
export function highlightLines(text: string, language: string | undefined): string[] {
  if (!language || text.length > MAX) return text.split("\n").map(escape);
  return splitLines(hljs.highlight(text, { language, ignoreIllegals: true }).value);
}

/** Coupe du HTML coloré en lignes, en refermant puis rouvrant les balises qui en couvrent plusieurs. */
export function splitLines(html: string): string[] {
  const open: string[] = [];
  return html.split("\n").map((line) => {
    const start = open.join("");
    for (const tag of line.match(/<\/?span[^>]*>/g) ?? []) {
      if (tag.startsWith("</")) open.pop();
      else open.push(tag);
    }
    return start + line + "</span>".repeat(open.length);
  });
}
