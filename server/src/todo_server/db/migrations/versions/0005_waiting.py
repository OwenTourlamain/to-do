"""Waiting tasks: what for, and until when.

Revision ID: 0005
Revises: 0004
Created: 2026-12-24 15:50:00
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op

import todo_server.db.types

revision: str = "0005"
down_revision: str | None = "0004"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    with op.batch_alter_table("tasks", schema=None) as batch_op:
        batch_op.add_column(sa.Column("waiting_reason", sa.Text(), nullable=True))
        batch_op.add_column(
            sa.Column(
                "waiting_until", todo_server.db.types.UtcDateTime(timezone=True), nullable=True
            )
        )


def downgrade() -> None:
    raise NotImplementedError("Migrations are forward-only.")
