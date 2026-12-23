# Menus: glass cards and movement

**Why.** Owner, 23 Dec 2026: "Give every menu a facelift animate it aswell so it looks high quality", then, after trying a tap-through
preview: "Yes perfect go for it refine it a small amount and build option 1".

**Goals.** Every page of the phone app, Diagnostics, Logs, every pop-up, and Drive Mode's More, Go and Radio look and move as one.
Every setting stays. It follows the app's own animation switch, also with the phone's animations off.
**Not.** Android Auto (Google's templates), Drive Mode's green/red question, real blur, new features.

## Approaches
1. **Glass** (picked): see-through cards on a sky that stays put, icon rows, sheets from below.
2. Open: no cards, larger words. Calmer, but long settings pages lose their grouping.
3. Only the movement on today's cards. Least work, least change to see.

## What you see
- **Page**: the sky fills it and stays while the page scrolls. Head: back, icon 34, name 31, one state line; after 72 dp of scrolling it is
  a 64 high bar with the name at 20. Home keeps its scene; only a shade behind the clock when scrolled.
- **Card**: white 8%, corners 22, a light upper edge, hairlines that start after the icons. Row: 64 or higher, icon 26, name 16, line 14.
  In a card all rows have an icon or none.
- **Switch row**: its explanation is folded; it opens when you switch it on or tap the name. What depends on the switch (steppers, choices,
  a map that is missing, loading or failed) is never hidden behind that tap.
- **Choices** (voice style, theme): tiles with one frame that slides to the chosen one.
- **Pop-up**: `Sheet`, up from below; drag it down, tap beside it or go back to close it.

## How it moves (`Motion`, never Android's animators)
- Open: the row's icon and name fly to the head (460 ms), the page fades in (260), blocks rise 30 dp one after another (520, 55 apart),
  line icons draw themselves. Back: the other way, to the row you came from, at the place where you had scrolled to.
- Redraw: a page is still built again from the settings. What is new unfolds (360), what is gone folds away, numbers roll (280),
  switches and frames go on from where they were. A redraw halfway goes on, it does not start over.
- Theme: the new colours melt over the page (700).
- Going somewhere while something still moves: that ends at once.
