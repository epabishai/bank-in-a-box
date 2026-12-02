import { readFileSync } from "node:fs";
import { cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { axe } from "jest-axe";
import { afterEach, describe, expect, it, vi } from "vitest";
import ThemeSwitcher from "./ThemeSwitcher.jsx";

const html = readFileSync("index.html", "utf8");
const bootstrap = new DOMParser().parseFromString(html, "text/html").querySelector("script:not([src])").textContent;

function restoreBeforePaint() {
  new Function("localStorage", "document", bootstrap)(localStorage, document);
}

afterEach(() => {
  cleanup();
  localStorage.clear();
  delete document.documentElement.dataset.theme;
  vi.restoreAllMocks();
});

describe("ThemeSwitcher", () => {
  it("selects and persists both themes and restores the saved selection before rendering", () => {
    const { unmount } = render(<ThemeSwitcher />);
    fireEvent.click(screen.getByRole("button", { name: "Theme" }));
    fireEvent.click(screen.getByRole("radio", { name: /GitHub Dark/ }));
    expect(document.documentElement).toHaveAttribute("data-theme", "github-dark");
    expect(localStorage.getItem("theme")).toBe("github-dark");
    expect(screen.getByRole("radio", { name: /GitHub Dark/ })).toBeChecked();
    expect(screen.getByText("Selected ✓")).toBeInTheDocument();

    unmount();
    delete document.documentElement.dataset.theme;
    restoreBeforePaint();
    expect(document.documentElement).toHaveAttribute("data-theme", "github-dark");
    render(<ThemeSwitcher />);
    fireEvent.click(screen.getByRole("button", { name: "Theme" }));
    expect(screen.getByRole("radio", { name: /GitHub Dark/ })).toBeChecked();
    fireEvent.click(screen.getByRole("radio", { name: /Default/ }));
    expect(document.documentElement).toHaveAttribute("data-theme", "default");
    expect(localStorage.getItem("theme")).toBe("default");
  });

  it("supports arrow keys, focus, Escape and dismissal outside the picker", async () => {
    const { container } = render(<ThemeSwitcher />);
    const trigger = screen.getByRole("button", { name: "Theme" });
    fireEvent.keyDown(trigger, { key: "ArrowDown" });
    expect(localStorage.getItem("theme")).toBeNull();
    fireEvent.click(trigger);
    const group = screen.getByRole("radiogroup", { name: "Theme" });
    const defaultRadio = within(group).getByRole("radio", { name: /Default/ });
    defaultRadio.focus();
    fireEvent.keyDown(defaultRadio, { key: "ArrowDown" });
    const github = within(group).getByRole("radio", { name: /GitHub Dark/ });
    expect(github).toBeChecked();
    expect(github).toHaveFocus();
    fireEvent.keyDown(github, { key: "ArrowLeft" });
    expect(defaultRadio).toBeChecked();
    expect(defaultRadio).toHaveFocus();
    expect(await axe(container)).toHaveNoViolations();
    fireEvent.keyDown(defaultRadio, { key: "Escape" });
    expect(screen.queryByRole("radiogroup")).not.toBeInTheDocument();
    expect(trigger).toHaveFocus();
    fireEvent.click(trigger);
    fireEvent.pointerDown(document.body);
    expect(screen.queryByRole("radiogroup")).not.toBeInTheDocument();
  });

  it("defaults safely for invalid or unavailable storage", () => {
    localStorage.setItem("theme", "unknown");
    restoreBeforePaint();
    expect(document.documentElement).not.toHaveAttribute("data-theme");
    vi.spyOn(Storage.prototype, "getItem").mockImplementation(() => { throw new Error("blocked"); });
    expect(restoreBeforePaint).not.toThrow();
    vi.spyOn(Storage.prototype, "setItem").mockImplementation(() => { throw new Error("blocked"); });
    render(<ThemeSwitcher />);
    fireEvent.click(screen.getByRole("button", { name: "Theme" }));
    fireEvent.click(screen.getByRole("radio", { name: /GitHub Dark/ }));
    expect(document.documentElement).toHaveAttribute("data-theme", "github-dark");
  });
});
