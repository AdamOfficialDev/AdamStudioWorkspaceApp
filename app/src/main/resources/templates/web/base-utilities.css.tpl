.adam-interactive {
  transition: transform 160ms cubic-bezier(0.22, 1, 0.36, 1), opacity 160ms ease, background-color 160ms ease, border-color 160ms ease;
}
.adam-interactive:active {
  transform: scale(0.98);
}
.adam-below-fold {
  content-visibility: auto;
  contain-intrinsic-size: auto 560px;
}

@keyframes adamEnter {
  from { opacity: 0; transform: translate3d(0, 8px, 0); }
  to { opacity: 1; transform: translate3d(0, 0, 0); }
}
@keyframes adamPop {
  from { opacity: 0; transform: translate3d(0, -4px, 0) scale(0.98); }
  to { opacity: 1; transform: translate3d(0, 0, 0) scale(1); }
}
@keyframes adamShimmer {
  0%, 100% { opacity: 0.55; }
  50% { opacity: 0.9; }
}

@media (prefers-reduced-motion: reduce) {
  *, *::before, *::after {
    animation-duration: 0.01ms !important;
    transition-duration: 0.01ms !important;
    scroll-behavior: auto !important;
  }
}
