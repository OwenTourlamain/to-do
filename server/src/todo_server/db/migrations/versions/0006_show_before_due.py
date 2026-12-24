"""Show a task some days before it is due.

Revision ID: 0006
Revises: 0005
Created: 2026-12-24 15:35:00
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op

revision: str = "0006"
down_revision: str | None = "0005"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    with op.batch_alter_table("tasks", schema=None) as batch_op:
        batch_op.add_column(sa.Column("show_days_before", sa.Integer(), nullable=True))


def downgrade() -> None:
    raise NotImplementedError("Migrations are forward-only.")
