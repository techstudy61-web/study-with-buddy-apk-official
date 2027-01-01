const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('SWBNativeBridge', {
  isNativeApk: false,
  isNativeDesktop: true,
  platform: 'windows',
  version: '1.0.0',
  floatingOverlay: {
    isSupported: true,
    hasPermission: () => true,
    requestPermission: () => {},
    show: (a, b, c, d) => {
      let payload;
      if (typeof a === 'object' && a !== null) {
        payload = {
          timeText: String(a.timeText || a.time || '25:00'),
          label: String(a.label || a.subject || 'Focus'),
          accent: String(a.accent || a.color || '#22D3EE'),
          isRunning: a.isRunning !== false,
        };
      } else {
        payload = {
          timeText: String(a || '25:00'),
          label: String(b || 'Focus'),
          accent: String(c || '#22D3EE'),
          isRunning: d !== false,
        };
      }
      ipcRenderer.send('swb-overlay-show', payload);
    },
    update(a, b, c, d) {
      this.show(a, b, c, d);
    },
    hide: () => ipcRenderer.send('swb-overlay-hide'),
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
