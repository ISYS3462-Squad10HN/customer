-- A reversal belongs to its refund. Only the two owner decisions compete for the ID.
CREATE UNIQUE INDEX IF NOT EXISTS commerce_unique_owner_action
    ON commerce_settlement (action_id) WHERE operation IN ('RELEASE', 'REFUND');
