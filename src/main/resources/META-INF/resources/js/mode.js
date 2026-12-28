/** Shows or hides the note about the maintenance mode, as soon as an answer of the server tells about it. */
export function showMaintenanceMode(active) {
  document.getElementById('maintenance-mode').hidden = !active;
}

/** The status of the answer to a new job in this mode. */
export const MAINTENANCE = 503;
