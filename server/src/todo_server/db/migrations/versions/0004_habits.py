"""Habits: a target interval, and when each task was last done.

Revision ID: 0004
Revises: 0003
Created: 2026-12-24 15:30:00
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op

import todo_server.db.types

revision: str = "0004"
down_revision: str | None = "0003"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    with op.batch_alter_table("tasks", schema=None) as batch_op:
        batch_op.add_column(sa.Column("target_interval", sa.String(length=16), nullable=True))
    with op.batch_alter_table("task_state", schema=None) as batch_op:
        batch_op.add_column(
            sa.Column(
                "last_done_at", todo_server.db.types.UtcDateTime(timezone=True), nullable=True
            )
        )
    op.execute(
        "UPDATE task_state SET last_done_at = (SELECT MAX(at) FROM completions"
        " WHERE completions.task_id = task_state.task_id AND kind = 'done' AND undone_at IS NULL)"
    )


def downgrade() -> None:
    raise NotImplementedError("Migrations are forward-only.")
