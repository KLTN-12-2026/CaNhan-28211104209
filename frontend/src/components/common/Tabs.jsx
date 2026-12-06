import { useId, useRef, useState } from "react";

/**
 * RT-TABS: accessible tabs shared by long pages (WAI-ARIA tabs pattern, automatic activation).
 * Every panel stays mounted and inactive ones are hidden, so forms and fetched results keep their state
 * when the user switches tabs. `value`/`onChange` make it controlled; otherwise `defaultValue` (or the first tab) is used.
 * tabs: [{ id, label, content, hidden? }] — a tab with hidden: true is not shown at all; with a single tab left
 * its content is shown without a tab bar.
 */
export default function Tabs({ label, tabs, value, defaultValue, onChange, className = "" }) {
  const shown = tabs.filter((tab) => tab && !tab.hidden);
  const [own, setOwn] = useState(defaultValue);
  const wanted = value ?? own;
  const active = shown.some((tab) => tab.id === wanted) ? wanted : shown[0]?.id;
  const base = useId();
  const buttons = useRef({});
  if (!shown.length) return null;
  // One section left (e.g. no trip route for this booking): nothing to choose, so no tab bar.
  if (shown.length === 1) return <div className={className}>{shown[0].content}</div>;

  const select = (id, focus = false) => {
    if (value === undefined) setOwn(id);
    onChange?.(id);
    if (focus) buttons.current[id]?.focus();
  };
  const onKeyDown = (event) => {
    const index = shown.findIndex((tab) => tab.id === active);
    const next = {
      ArrowRight: (index + 1) % shown.length,
      ArrowLeft: (index - 1 + shown.length) % shown.length,
      Home: 0,
      End: shown.length - 1,
    }[event.key];
    if (next === undefined) return;
    event.preventDefault();
    select(shown[next].id, true);
  };

  return (
    <div className={className}>
      <div
        aria-label={label}
        className="mb-5 flex flex-wrap gap-2 border-b border-slate-200 pb-3"
        onKeyDown={onKeyDown}
        role="tablist"
      >
        {shown.map((tab) => {
          const selected = tab.id === active;
          return (
            <button
              aria-controls={`${base}-panel-${tab.id}`}
              aria-selected={selected}
              className={selected ? "btn" : "btn-secondary"}
              id={`${base}-tab-${tab.id}`}
              key={tab.id}
              onClick={() => select(tab.id)}
              ref={(node) => {
                buttons.current[tab.id] = node;
              }}
              role="tab"
              tabIndex={selected ? 0 : -1}
              type="button"
            >
              {tab.label}
            </button>
          );
        })}
      </div>
      {shown.map((tab) => (
        <div
          aria-labelledby={`${base}-tab-${tab.id}`}
          hidden={tab.id !== active}
          id={`${base}-panel-${tab.id}`}
          key={tab.id}
          role="tabpanel"
          tabIndex={0}
        >
          {tab.content}
        </div>
      ))}
    </div>
  );
}
