"""Completions remember which due time they were for, and can be undone.

Revision ID: 0003
Revises: 0002
Created: 2026-12-24 15:10:00
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op

import todo_server.db.types

revision: str = "0003"
down_revision: str | None = "0002"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    with op.batch_alter_table("completions", schema=None) as batch_op:
        batch_op.add_column(
            sa.Column("due_at", todo_server.db.types.UtcDateTime(timezone=True), nullable=True)
        )
        batch_op.add_column(
            sa.Column("due_all_day", sa.Boolean(), nullable=False, server_default=sa.false())
        )
        batch_op.add_column(
            sa.Column("undone_at", todo_server.db.types.UtcDateTime(timezone=True), nullable=True)
        )


def downgrade() -> None:
    raise NotImplementedError("Migrations are forward-only.")
