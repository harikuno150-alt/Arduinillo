function showConfirmation(data) {
  document.documentElement.dataset.bsTheme = data.theme;
  document.title = data.title;
  for (const id of ['title', 'description', 'cancel', 'confirm']) {
    document.getElementById(id).textContent = data[id];
  }
  const modal = document.getElementById('confirmation');
  modal.addEventListener('shown.bs.modal', () => document.getElementById('cancel').focus(), { once: true });
  modal.addEventListener('hidden.bs.modal', () => window.location.assign('/confirmation-action/cancel'), { once: true });
  new bootstrap.Modal(modal, { backdrop: 'static' }).show();
  return true;
}
