<script setup lang="ts">
defineProps<{name:string}>()
const paths:Record<string,string>={
 inbox:'M3 14l3-10h12l3 10v6H3z M3 14h5l2 3h4l2-3h5',
 assets:'M12 2 2 7l10 5 10-5z M2 12l10 5 10-5 M2 17l10 5 10-5',
 revocations:'M5 4h14v17H5z M9 2h6v4H9z M8 13l3 3 5-6',
 onboarding:'M9 5h12v14H9 M3 12h12 M11 8l4 4-4 4',
 operations:'M3 3h7v7H3z M14 3h7v7h-7z M3 14h7v7H3z M14 14h7v7h-7z',
 agents:'M4 7h16v13H4z M12 3v4 M8 12v2 M16 12v2 M1 12v4 M23 12v4',
 applications:'M3 4h18v16H3z M3 9h18 M7 6.5h1',
 bindings:'M10 13a5 5 0 0 0 7 0l3-3a5 5 0 0 0-7-7l-2 2 M14 11a5 5 0 0 0-7 0l-3 3a5 5 0 0 0 7 7l2-2',
 keys:'M14 13a6 6 0 1 0-3-3L3 18v4h4v-3h3v-3z M17 7h.1',
 enrollments:'M15 8a4 4 0 1 1-8 0 4 4 0 0 1 8 0 M3 21v-2a5 5 0 0 1 5-5h5 M19 13v8 M15 17h8',
 gateway:'M12 2l9 4v6q-1 7-9 10-8-3-9-10V6z M8 12l3 3 5-6',
 sources:'M3 6a9 3 0 1 0 18 0 9 3 0 1 0-18 0 M3 6v12a9 3 0 0 0 18 0V6 M3 12a9 3 0 0 0 18 0',
 identity:'M2 12h5l3-8 4 16 3-8h5',
 audit:'M5 3h14v18H5z M9 8h6 M9 12h6 M9 16h4',
 refresh:'M20 11a8 8 0 1 0-2 7 M20 5v6h-6',
 search:'M17 10a7 7 0 1 1-14 0 7 7 0 1 1 14 0 M15 15l6 6',
 risk:'M12 3 2 20h20z M12 9v4 M12 16h.1',
 logout:'M10 4H4v16h6 M10 12h12 M17 7l5 5-5 5',
 arrow:'M5 12h14 M13 6l6 6-6 6'
}
</script>
<template><svg width="19" height="19" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path :d="paths[name]"/></svg></template>
