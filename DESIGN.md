# DESIGN.md — SonyLink Dark Slate Design System

SonyLink's visual language adapts **Readest's Adwaita-aligned Dark Slate system** to a native Android photography companion. New UI work must follow these rules instead of reaching for default Material 3 widgets.

---

## 1. Core Principles

1. **Content first, chrome recedes**: The photograph and its true color rendition are the product. Toolbars, badges, and sheets must never compete visually with the image.
2. **Three-tier flat surface hierarchy + `1dp` hairline borders**: No Material elevation drop shadows, no FABs, no oversized tonal blobs. Hierarchy is expressed strictly via background luminance steps and `1dp` borders.
3. **Brand color is reserved for true CTAs**: `Accent (#8DB9E8)` is reserved for the primary call-to-action on a surface (such as `显示原图`) and the active navigation indicator. Informational banners, secondary buttons, and settings rows remain neutral (`TextPrimary` / `TextCode`).
4. **No Material ripple inks or scale transforms**: Android Material radial ripple animations and hover/press `scale` transforms break calm visual inspection. Use `slateClickable` (instant `150ms` surface/border shift, `indication = null`).
5. **Every sheet or panel opens with Title + One-Line Description**: Start modal sheets and empty-state panels with a clear `titleMedium` heading followed by a concise single-line `TextMuted` description (omit trailing period on single-sentence descriptions).
6. **Zero color-bias calibration mode**: In the photo viewer, tapping once hides all chrome and transitions the canvas from `BgDeep (#080D14)` to pure neutral `PureBlack (#000000)` so human simultaneous-contrast perception does not shift white-balance judgement.

---

## 2. Color Tokens (`SlateColors`)

| Tier / Role | Token | Hex | Usage |
| :--- | :--- | :--- | :--- |
| **Window** | `BgPrimary` | `#0B1119` | Outermost album & favorites backdrop |
| **Canvas** | `BgDeep` / `PureBlack` | `#080D14` / `#000000` | Photo viewer backdrop (`#000000` in immersive mode) & code blocks |
| **Bar / View** | `SurfaceBar` | `#0E1622` | Top header bar, bottom navigation bar, floating viewer HUD |
| **Card** | `SurfaceCard` | `#131D2B` | Modal sheets, `BoxedList` containers, empty-state guide card |
| **Chip / Control** | `SurfaceChip` / `SurfaceSelected` | `#162232` / `#182538` | Status pills, flat action buttons, pressed/selected surface state |
| **Hairline** | `BorderSubtle` / `BorderCard` | `#1F2E40` / `#243447` | `1dp` bar dividers, `BoxedList` row dividers, card & button outlines |
| **Typography** | `TextStrong` / `TextPrimary` / `TextMuted` | `#F4F8FC` / `#E8EEF6` / `#9EB1C7` | Titles, primary labels, secondary hints |
| **Technical Mono** | `TextCode` | `#E2EBF5` | Monospace filenames (`DSC01234.JPG`), EXIF strip, IP:Port |
| **Accent CTA** | `Accent` / `BorderAccentMuted` | `#8DB9E8` / `#4A6F98` | Primary CTA (`显示原图`) & active tab accent (max 1 CTA per surface) |
| **Semantic** | `Heart` / `OnlineMint` | `#E06C75` / `#72C69B` | Desaturated coral favorite heart & active connection status dot |

---

## 3. Component Archetypes

- **Header Icon Action (Circular Ghost)**: `CircleShape` (`34dp` visual pill inside `>= 42dp` hit target), `SurfaceChip` fill, subtle `1dp BorderSubtle` outline. Used for top-bar Settings and Viewer Back buttons.
- **BoxedList (`RoundedCornerShape(8.dp)`)**: Grouped key-value rows or settings items inside `SurfaceCard` / `BgDeep` with `1dp BorderCard` outer border, `1dp BorderSubtle` internal row dividers, uniform row height (`>= 44dp`), start-aligned label (`TextMuted`), and end-aligned monospace value (`TextCode`).
- **Action Buttons**: Uniform height within the same row (`42dp` minimum touch height on mobile bars), `RoundedCornerShape(8.dp)`.
- **Toast**: Single `SurfaceCard` + `1dp BorderCard` pill at bottom; fades opacity only (`150ms`), never slides or bounces across the screen.

---

## 4. Safe Area Insets (Portrait & Landscape)

Photographers frequently rotate phones to **landscape** to inspect `3:2` horizontal A7C II photos. Every edge-anchored bar and overlay must clear:

1. **Top**: `WindowInsets.statusBars` + `WindowInsets.displayCutout` top edge.
2. **Bottom**: `WindowInsets.navigationBars` (handles both gesture pill and 3-button Android navigation bars).
3. **Horizontal (Left / Right in Landscape)**: `WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)` on top bars, bottom bars, and floating viewer controls so camera punch-holes and landscape side navigation bars never obscure the Back button, photo counter, or action bar.

---

## 5. Anti-Patterns (Do Not Introduce)

- ❌ Using default Material `Button`, `FloatingActionButton`, `Card(elevation = ...)`, or radial ripple `.clickable {}`.
- ❌ Painting informational banners or multiple sibling buttons in `Accent (#8DB9E8)`.
- ❌ Mixing different button heights inside the same header or footer row.
- ❌ Omitting horizontal cutout insets on full-screen viewer chrome.
