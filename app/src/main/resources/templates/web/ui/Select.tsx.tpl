'use client';

import React, { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { Check, ChevronDown, Search } from 'lucide-react';
import { cn } from '@/lib/cn';

export interface SelectOption {
  value: string;
  label: string;
  description?: string;
}

export interface SelectProps {
  value: string;
  onChange: (value: string) => void;
  options: SelectOption[];
  placeholder?: string;
  label?: string;
  className?: string;
}

interface MenuCoords {
  top: number;
  left: number;
  width: number;
  placeAbove: boolean;
}

export function Select({
  value,
  onChange,
  options,
  placeholder = 'Pilih opsi',
  label,
  className,
}: SelectProps) {
  const [open, setOpen] = useState(false);
  const [query, setQuery] = useState('');
  const [activeIndex, setActiveIndex] = useState(0);
  const [coords, setCoords] = useState<MenuCoords | null>(null);
  const rootRef = useRef<HTMLDivElement | null>(null);
  const triggerRef = useRef<HTMLButtonElement | null>(null);
  const menuRef = useRef<HTMLDivElement | null>(null);
  const selected = options.find((o) => o.value === value);

  const filtered = useMemo(() => {
    const clean = query.trim().toLowerCase();
    if (!clean) return options;
    return options.filter((o) => o.label.toLowerCase().includes(clean));
  }, [options, query]);

  useLayoutEffect(() => {
    if (!open) return;
    function updatePosition() {
      const btn = triggerRef.current;
      if (!btn) return;
      const rect = btn.getBoundingClientRect();
      const spaceBelow = window.innerHeight - rect.bottom;
      const placeAbove = spaceBelow < 240 && rect.top > 240;
      const width = Math.min(rect.width, Math.max(160, window.innerWidth - 16));
      const left = Math.max(8, Math.min(rect.left, window.innerWidth - width - 8));
      setCoords({
        top: placeAbove ? rect.top - 6 : rect.bottom + 6,
        left,
        width,
        placeAbove,
      });
    }
    updatePosition();
    window.addEventListener('resize', updatePosition);
    window.addEventListener('scroll', updatePosition, true);
    return () => {
      window.removeEventListener('resize', updatePosition);
      window.removeEventListener('scroll', updatePosition, true);
    };
  }, [open]);

  useEffect(() => {
    if (!open) {
      setQuery('');
      setActiveIndex(0);
      return;
    }
    function handleOutside(event: MouseEvent) {
      const target = event.target as Node;
      if (rootRef.current?.contains(target) || menuRef.current?.contains(target)) return;
      setOpen(false);
    }
    document.addEventListener('mousedown', handleOutside);
    return () => document.removeEventListener('mousedown', handleOutside);
  }, [open]);

  function handleKeyDown(e: React.KeyboardEvent<HTMLElement>) {
    if (e.key === 'Escape') {
      setOpen(false);
      triggerRef.current?.focus();
      return;
    }
    if (e.key === 'ArrowDown') {
      e.preventDefault();
      if (!open) setOpen(true);
      else setActiveIndex((prev) => Math.min(Math.max(0, filtered.length - 1), prev + 1));
    } else if (e.key === 'ArrowUp') {
      e.preventDefault();
      setActiveIndex((prev) => Math.max(0, prev - 1));
    } else if (e.key === 'Enter' && open && filtered[activeIndex]) {
      e.preventDefault();
      onChange(filtered[activeIndex].value);
      setOpen(false);
      triggerRef.current?.focus();
    }
  }

  const menuContent = open && coords ? (
    <div
      ref={menuRef}
      style={{
        position: 'fixed',
        top: coords.top,
        left: coords.left,
        width: coords.width,
        transform: coords.placeAbove ? 'translateY(-100%)' : undefined,
        zIndex: 9999,
      }}
    >
      <div className="animate-pop overflow-hidden rounded-[var(--radius-card)] border border-[var(--border)] bg-[var(--surface)] p-1.5 shadow-soft">
        {options.length > 6 ? (
          <div className="relative mb-1.5">
            <Search className="pointer-events-none absolute left-2.5 top-1/2 h-3.5 w-3.5 -translate-y-1/2 text-[var(--ink-muted)]" />
            <input
              type="text"
              aria-label="Cari opsi"
              value={query}
              onKeyDown={handleKeyDown}
              onChange={(e) => {
                setQuery(e.target.value);
                setActiveIndex(0);
              }}
              placeholder="Cari..."
              className="w-full min-h-[44px] sm:min-h-[36px] rounded-lg border border-[var(--border)] bg-[var(--surface-elevated)] pl-8 pr-2.5 text-xs text-[var(--ink)] focus:outline-none"
            />
          </div>
        ) : null}
        <ul role="listbox" className="max-h-56 overflow-y-auto space-y-0.5">
          {filtered.map((opt, idx) => {
            const isSelected = opt.value === value;
            return (
              <li
                key={opt.value}
                role="option"
                aria-selected={isSelected}
                onMouseEnter={() => setActiveIndex(idx)}
                onClick={() => {
                  onChange(opt.value);
                  setOpen(false);
                }}
                className={cn(
                  'flex min-h-[40px] cursor-pointer items-center justify-between gap-2 rounded-lg px-2.5 py-2 text-sm transition-colors',
                  idx === activeIndex || isSelected ? 'bg-[var(--surface-elevated)] text-[var(--ink)]' : 'text-[var(--ink-muted)]',
                )}
              >
                <span className="truncate">{opt.label}</span>
                {isSelected ? <Check className="h-4 w-4 shrink-0 text-[var(--accent)]" /> : null}
              </li>
            );
          })}
          {filtered.length === 0 ? (
            <li className="px-2.5 py-3 text-center text-xs text-[var(--ink-muted)]">Tidak ditemukan</li>
          ) : null}
        </ul>
      </div>
    </div>
  ) : null;

  return (
    <div ref={rootRef} className={cn('relative w-full space-y-1.5', className)}>
      {label ? <span className="block text-xs font-medium text-[var(--ink-muted)]">{label}</span> : null}
      <button
        ref={triggerRef}
        type="button"
        aria-haspopup="listbox"
        aria-expanded={open}
        onClick={() => setOpen((v) => !v)}
        onKeyDown={handleKeyDown}
        className="adam-interactive flex w-full min-h-[44px] items-center justify-between gap-2 rounded-[var(--radius-control)] border border-[var(--border)] bg-[var(--surface)] px-3.5 py-2 text-left text-sm text-[var(--ink)] hover:bg-[var(--surface-elevated)]"
      >
        <span className={cn('truncate', !selected && 'text-[var(--ink-muted)]')}>
          {selected ? selected.label : placeholder}
        </span>
        <ChevronDown className={cn('h-4 w-4 shrink-0 text-[var(--ink-muted)] transition-transform duration-150', open && 'rotate-180')} />
      </button>

      {menuContent && typeof document !== 'undefined' ? createPortal(menuContent, document.body) : null}
    </div>
  );
}
