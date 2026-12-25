/** Interface text of the interpretation of a draft (P08.8-F). Total: an unknown reason gets the general sentence, never a code. */

/** Labels of the interpretation block. */
export function intentLabels() {
  return {
    ask: $localize`:@@campaign.intent.ask:Interpret as an action`,
    help: $localize`:@@campaign.intent.help:Interpreting sends your draft to the configured AI model, which only proposes an action. Nothing happens until you confirm it.`,
    off: $localize`:@@campaign.intent.off:Interpreting drafts is turned off. Choose an action below instead.`,
    unavailable: $localize`:@@campaign.intent.unavailable:No AI model can interpret drafts right now. Choose an action below instead.`,
    pending: $localize`:@@campaign.intent.pending:Interpreting your draft…`,
    stop: $localize`:@@campaign.intent.stop:Stop`,
    understood: $localize`:@@campaign.intent.understood:Understood from your draft`,
    questionTitle: $localize`:@@campaign.intent.questionTitle:One question first`,
    none: $localize`:@@campaign.intent.none:None of these`,
    stopped: $localize`:@@campaign.intent.stopped:Interpreting was stopped. Nothing was changed.`,
    stale: $localize`:@@campaign.intent.stale:Things changed while your draft was being interpreted. Interpret it again.`,
    edited: $localize`:@@campaign.intent.edited:Your draft changed, so the earlier interpretation was dropped.`,
    lost: $localize`:@@campaign.intent.lost:The connection was lost while interpreting. Nothing was changed; interpret it again.`,
    timedOut: $localize`:@@campaign.intent.timedOut:Interpreting took too long and was stopped. Try again, or choose an action below.`,
    failed: $localize`:@@campaign.intent.failed:Your draft could not be interpreted. Try again, or choose an action below.`,
  };
}

/** Why the words led to no action: the reason of a `declined` or `failed` interpretation in words. */
export function intentReasonMessage(reason: string): string {
  switch (reason) {
    case 'missing-information': return $localize`:@@campaign.intent.missing:Your draft leaves out something needed. Add it and try again, or choose an action below.`;
    case 'unsupported-intention': return $localize`:@@campaign.intent.unsupported:That cannot be done as one action yet. Try simpler words, or choose an action below.`;
    case 'not-permitted': return $localize`:@@campaign.intent.notPermitted:Nothing you can do here matches your draft. Write something else, or choose an action below.`;
    case 'no-model': return $localize`:@@campaign.intent.noModel:No usable model is assigned to this kind of task. Check Settings → Models, or choose an action below.`;
    case 'limit': return $localize`:@@campaign.intent.limit:The AI model cannot take more work right now. Try again later, or choose an action below.`;
    case 'timed-out': return intentLabels().timedOut;
    case 'disabled': return intentLabels().off;
    case 'unavailable': return intentLabels().unavailable;
    default: return intentLabels().failed;
  }
}
