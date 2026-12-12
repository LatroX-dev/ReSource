package dev.latrox.resourceunified.migration.ui;

import dev.latrox.resourceunified.migration.ui.MigrationUiPayloads.ActionFeedback;
import dev.latrox.resourceunified.migration.ui.MigrationUiPayloads.FeedbackKind;
import dev.latrox.resourceunified.migration.ui.MigrationUiPayloads.LastResultStatus;
import dev.latrox.resourceunified.migration.ui.MigrationUiState.ReceiptSnapshot;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MigrationReceiptTest {
    @Test
    void deniedFeedbackCannotDiscloseReceiptOrTransactionState() {
        var denied = new ActionFeedback(FeedbackKind.DENIED, LastResultStatus.READY_INSTALL, "private path", true);
        assertEquals(LastResultStatus.NONE, denied.lastResultStatus());
        assertEquals("", denied.lastResultText());
        assertFalse(denied.pendingTransaction());
    }

    @Test
    void staleOrOppositeDirectionApprovalIsNotSuccess() {
        var old = new ReceiptSnapshot(LastResultStatus.READY_INSTALL, "READY install\nBackup: old", false);
        var fresh = new ReceiptSnapshot(LastResultStatus.READY_INSTALL, "READY install\nBackup: new", false);
        assertEquals(ReceiptSnapshot.EMPTY, MigrationUiState.resultForAttempt(old, old, false));
        assertEquals(ReceiptSnapshot.EMPTY, MigrationUiState.resultForAttempt(old, fresh, true));
        assertEquals(fresh, MigrationUiState.resultForAttempt(old, fresh, false));
        assertEquals(LastResultStatus.OTHER, MigrationUiState.classifyReceipt("READY install-incomplete"));
    }
}
