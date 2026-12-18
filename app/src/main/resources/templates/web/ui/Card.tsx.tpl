import React from 'react';
import { cn } from '@/lib/cn';

export interface CardProps extends React.HTMLAttributes<HTMLDivElement> {
  elevated?: boolean;
}

export function Card({ elevated = false, className, ...props }: CardProps) {
  return (
    <div
      {...props}
      className={cn(
        'rounded-[var(--radius-card)] border border-[var(--border)] p-5 shadow-soft',
        elevated ? 'bg-[var(--surface-elevated)]' : 'bg-[var(--surface)]',
        className,
      )}
    />
  );
}
