import { defineComponent, h, mergeProps, type PropType } from "vue";

export type IconNode = readonly [tag: "path" | "rect" | "circle" | "ellipse" | "line" | "polyline", attributes: Readonly<Record<string, string | number>>];

/** Geometry lives in the 24px design grid; sizing follows the surrounding control. */
export function createIcon(name: string, nodes: readonly IconNode[]) {
  const id = name.replace(/Icon$/, "").replace(/([a-z0-9])([A-Z])/g, "$1-$2").toLowerCase();
  return defineComponent({
    name,
    inheritAttrs: false,
    props: {
      size: { type: [String, Number] as PropType<string | number>, default: "1em" },
      color: { type: String, default: "currentColor" },
      strokeWidth: { type: [String, Number] as PropType<string | number>, default: 1.65 }
    },
    setup(props, { attrs, slots }) {
      return () => h("svg", mergeProps({
        xmlns: "http://www.w3.org/2000/svg",
        width: props.size, height: props.size, viewBox: "0 0 24 24",
        fill: "none", stroke: props.color, "stroke-width": props.strokeWidth,
        "stroke-linecap": "round", "stroke-linejoin": "round",
        focusable: "false",
        "aria-hidden": attrs["aria-label"] || attrs["aria-labelledby"] || slots.default ? undefined : "true",
        role: attrs["aria-label"] || attrs["aria-labelledby"] ? "img" : undefined,
        class: "db-icon", "data-icon": id,
        style: { display: "inline-block", verticalAlign: "middle", flexShrink: 0 }
      }, attrs), [
        ...nodes.map(([tag, attributes]) => h(tag, attributes)),
        ...(slots.default?.() ?? [])
      ]);
    }
  });
}
