const { contextBridge, ipcRenderer } = require('electron');

let pinnedState = false;

ipcRenderer.on('swb-overlay-state', (_event, isPinned) => {
  pinnedState = Boolean(isPinned);
});

function normalizePayload(a, b, c, d) {
  if (typeof a === 'object' && a !== null) {
    return {
      widgetKind: String(a.widgetKind || 'timer'),
      subject: String(a.subject || a.label || 'Deep Focus'),
      accentHex: String(a.accentHex || a.accent || a.color || '#10B981'),
      isRunning: a.isRunning !== false,
      strictMode: Boolean(a.strictMode),
      xpMultiplier: Number(a.xpMultiplier || (a.strictMode ? 2 : 1)),
      mode: String(a.mode || 'focus'),
      endsAtMs:
        typeof a.endsAtMs === 'number' && Number.isFinite(a.endsAtMs)
          ? a.endsAtMs
          : null,
      remainingSec: Math.max(0, Math.floor(Number(a.remainingSec ?? 1500) || 0)),
      totalSec: Math.max(1, Math.floor(Number(a.totalSec ?? 1500) || 1)),
      timeText: a.timeText ? String(a.timeText) : '',
      noteText: a.noteText ? String(a.noteText) : '',
      secondaryText: a.secondaryText ? String(a.secondaryText) : '',
      streakDays: Math.max(0, Math.floor(Number(a.streakDays ?? 1) || 0)),
    };
  }
  return {
    widgetKind: 'timer',
    subject: String(b || 'Deep Focus'),
    accentHex: String(c || '#10B981'),
    isRunning: d !== false,
    strictMode: false,
    xpMultiplier: 1,
    mode: 'focus',
    endsAtMs: null,
    remainingSec: 1500,
    totalSec: 1500,
    timeText: String(a || '25:00'),
    noteText: '',
    secondaryText: '',
    streakDays: 1,
  };
}

contextBridge.exposeInMainWorld('SWBNativeBridge', {
  isNativeApk: false,
  isNativeDesktop: true,
  platform: 'windows',
  version: '1.1.0',
  floatingOverlay: {
    isSupported: true,
    hasPermission: () => true,
    requestPermission: () => {},
    isPinned: () => pinnedState,
    pin: (payload) => {
      pinnedState = true;
      ipcRenderer.send('swb-overlay-show', normalizePayload(payload));
      return true;
    },
    unpin: () => {
      pinnedState = false;
      ipcRenderer.send('swb-overlay-hide');
      return true;
    },
    show: (a, b, c, d) => {
      pinnedState = true;
      ipcRenderer.send('swb-overlay-show', normalizePayload(a, b, c, d));
      return true;
    },
    update(a, b, c, d) {
      return this.show(a, b, c, d);
    },
    hide: () => {
      pinnedState = false;
      ipcRenderer.send('swb-overlay-hide');
    },
  },
  strictBlocker: {
    isSupported: false,
    isActive: () => false,
    hasPermission: () => false,
    requestPermission: () => {},
    start: () => {},
    enable: () => {},
    stop: () => {},
    disable: () => {},
    testRoast: () => {},
    triggerTestPopup: () => {},
  },
  stepTracker: {
    isAvailable: false,
    getTodaySteps: () => 0,
  },
  permissions: {
    status: () => ({ overlay: true, usageStats: false }),
    requestOverlay: () => {},
    requestUsageStats: () => {},
    requestRuntime: () => {},
  },
});
