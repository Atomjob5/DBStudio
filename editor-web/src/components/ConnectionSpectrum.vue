<template>
  <span v-if="enabled" class="connection-spectrum" :class="{ 'is-page-hidden': pageHidden }" aria-hidden="true">
    <span class="connection-spectrum__edge"><span class="connection-spectrum__gradient" /></span>
    <span class="connection-spectrum__inner" />
  </span>
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from "vue";

defineProps<{ enabled: boolean }>();
const pageHidden = ref(document.hidden);
function syncVisibility(): void { pageHidden.value = document.hidden; }
onMounted(() => {
  syncVisibility();
  document.addEventListener("visibilitychange", syncVisibility);
});
onBeforeUnmount(() => document.removeEventListener("visibilitychange", syncVisibility));
</script>

<style scoped>
.connection-spectrum {
  position: absolute;
  z-index: 2;
  inset: 0;
  border-radius: inherit;
  contain: layout paint style;
  pointer-events: none;
  display: none;
}
@supports ((mask-composite: exclude) or (-webkit-mask-composite: xor)) {
  .connection-spectrum { display: block; }
  .connection-spectrum__edge,
  .connection-spectrum__inner {
    position: absolute;
    display: block;
    overflow: hidden;
    pointer-events: none;
    -webkit-mask: linear-gradient(#000 0 0) content-box, linear-gradient(#000 0 0);
    -webkit-mask-composite: xor;
    mask: linear-gradient(#000 0 0) content-box, linear-gradient(#000 0 0);
    mask-composite: exclude;
  }
  .connection-spectrum__edge {
    inset: 0;
    padding: var(--db-spectrum-edge-width);
    border-radius: inherit;
    opacity: var(--db-spectrum-opacity);
  }
  .connection-spectrum__gradient {
    position: absolute;
    inset: 0 auto 0 0;
    width: 220%;
    background: var(--db-spectrum-gradient);
    animation: connection-spectrum-translate 5.6s linear infinite;
    will-change: transform;
  }
  .connection-spectrum__inner {
    inset: 1px;
    padding: 1px;
    border-radius: 9px;
    opacity: var(--db-spectrum-inner-opacity);
  }
  .connection-spectrum__inner::before {
    content: var(--db-spectrum-inner-content);
    position: absolute;
    inset: 0;
    background: var(--db-spectrum-inner-gradient);
    background-size: 220% 100%;
    background-position: 50% 50%;
  }
  :global(.connection-pill-wrap:hover .connection-spectrum__edge) { opacity: 1; }
  :global(.connection-pill-wrap:hover .connection-spectrum__inner) { opacity: 0.82; }
  :global(.connection-pill-wrap:focus-within .connection-spectrum__edge) { opacity: 0.38; }
  :global(.connection-pill-wrap:focus-within .connection-spectrum__inner) { opacity: 0.22; }
  .is-page-hidden .connection-spectrum__gradient,
  :global(.connection-pill-wrap:focus-within .connection-spectrum__gradient) {
    animation-play-state: paused;
    will-change: auto;
  }
}

@keyframes connection-spectrum-translate {
  /* The texture is 220% wide; travelling 120% of the frame is 6/11 of the texture. */
  0%, 100% { transform: translateX(0); }
  50% { transform: translateX(-54.5454545455%); }
}

@media (prefers-reduced-motion: reduce) {
  .connection-spectrum__gradient {
    animation: none !important;
    transform: translateX(-27.2727272727%);
    will-change: auto;
  }
}
</style>
