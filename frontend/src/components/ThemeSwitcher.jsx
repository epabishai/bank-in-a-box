import { useEffect, useRef, useState } from "react";

const themes = [
  { id: "default", name: "Default", description: "Vault modernism with blue accents" },
  { id: "github-dark", name: "GitHub Dark", description: "GitHub brand neutrals with GitHub Green" },
];

export default function ThemeSwitcher() {
  const [open, setOpen] = useState(false);
  const [theme, setTheme] = useState(() =>
    document.documentElement.dataset.theme === "github-dark" ? "github-dark" : "default",
  );
  const containerRef = useRef(null);
  const triggerRef = useRef(null);

  useEffect(() => {
    if (!open) return;
    function dismiss(event) {
      if (!containerRef.current?.contains(event.target)) setOpen(false);
    }
    document.addEventListener("pointerdown", dismiss);
    return () => document.removeEventListener("pointerdown", dismiss);
  }, [open]);

  function selectTheme(value) {
    setTheme(value);
    document.documentElement.dataset.theme = value;
    try {
      localStorage.setItem("theme", value);
    } catch {
      // The selected theme still applies for this session.
    }
  }

  function handleKeyDown(event) {
    if (event.key === "Escape") {
      setOpen(false);
      triggerRef.current?.focus();
    }
    if (event.target.type !== "radio" || !["ArrowLeft", "ArrowUp", "ArrowRight", "ArrowDown"].includes(event.key)) return;
    event.preventDefault();
    const next = theme === "default" ? "github-dark" : "default";
    selectTheme(next);
    containerRef.current?.querySelector(`input[value="${next}"]`)?.focus();
  }

  return (
    <div
      ref={containerRef}
      className="relative"
      onKeyDown={handleKeyDown}
      onBlur={(event) => {
        if (!event.currentTarget.contains(event.relatedTarget)) setOpen(false);
      }}
    >
      <button
        ref={triggerRef}
        type="button"
        aria-label="Theme"
        aria-expanded={open}
        aria-controls="theme-picker"
        onClick={() => setOpen(!open)}
        className="flex items-center gap-2 rounded-md border border-border px-3 py-2 text-sm font-medium hover:border-accent focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-accent"
      >
        <span aria-hidden="true">◐</span><span className="hidden sm:inline">Theme</span>
      </button>
      {open && (
        <div id="theme-picker" className="absolute right-0 z-20 mt-2 w-72 max-w-[calc(100vw-2rem)] rounded-lg border border-border bg-surface p-4 shadow-lg">
          <p id="theme-picker-label" className="mb-3 font-bold">Theme</p>
          <div role="radiogroup" aria-labelledby="theme-picker-label" className="space-y-3">
            {themes.map((option) => (
              <label key={option.id} className={`block cursor-pointer rounded-md border p-3 focus-within:outline-2 focus-within:outline-offset-2 focus-within:outline-accent ${theme === option.id ? "border-accent" : "border-border"}`}>
                <input className="sr-only" type="radio" name="theme" value={option.id} checked={theme === option.id} onChange={() => selectTheme(option.id)} />
                <span className="flex items-center justify-between gap-2">
                  <span className="font-medium">{option.name}</span>
                  {theme === option.id && <span className="text-sm text-accent">Selected ✓</span>}
                </span>
                <span className="mt-1 block text-sm text-muted">{option.description}</span>
                <span aria-hidden="true" className={`theme-preview-${option.id} mt-3 flex gap-2`}>
                  <span className="h-5 w-5 rounded-sm border border-border bg-[var(--preview-background)]" />
                  <span className="h-5 w-5 rounded-sm border border-border bg-[var(--preview-surface)]" />
                  <span className="h-5 w-5 rounded-sm bg-[var(--preview-accent)]" />
                </span>
              </label>
            ))}
          </div>
        </div>
      )}
    </div>
  );
}
