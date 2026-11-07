-- OutGate Family hub schema — migration 002.
-- Stable agent identity for hello idempotency (3.2 sync) and 3.3 pairing:
-- the device's agent_id (e.g. agent-9f2c from hello) is unique so repeated hellos
-- register once, and pairing later gates it with the pairing token.
ALTER TABLE device ADD COLUMN agent_id TEXT;
CREATE UNIQUE INDEX ux_device_agent ON device(agent_id) WHERE agent_id IS NOT NULL;
