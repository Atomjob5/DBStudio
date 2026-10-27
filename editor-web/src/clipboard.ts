export async function writeClipboardText(text: string): Promise<void> {
  try {
    await navigator.clipboard.writeText(text);
    return;
  } catch {
    const input = document.createElement("textarea");
    input.value = text;
    input.setAttribute("readonly", "");
    input.style.position = "fixed";
    input.style.opacity = "0";
    document.body.append(input);
    input.select();
    const copied = document.execCommand("copy");
    input.remove();
    if (!copied) throw new Error("浏览器拒绝访问剪贴板");
  }
}

/** Returns false when only the plain text representation could be written. */
export async function writeGridClipboard(text: string, html: string): Promise<boolean> {
  try {
    await navigator.clipboard.write([new ClipboardItem({
      "text/plain": new Blob([text], { type: "text/plain" }),
      "text/html": new Blob([html], { type: "text/html" })
    })]);
    return true;
  } catch {
    await writeClipboardText(text);
    return false;
  }
}
export async function readClipboardContent(): Promise<{ text: string; html: string }> {
  const items = await navigator.clipboard.read();
  let text = ""; let html = "";
  for (const item of items) {
    if (item.types.includes("text/plain")) text = await (await item.getType("text/plain")).text();
    if (item.types.includes("text/html")) html = await (await item.getType("text/html")).text();
  }
  return { text, html };
}
