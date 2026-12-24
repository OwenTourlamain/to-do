"""The next step of a long-term project.

Revision ID: 0007
Revises: 0006
Created: 2026-12-24 15:45:00
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op

revision: str = "0007"
down_revision: str | None = "0006"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    with op.batch_alter_table("tasks", schema=None) as batch_op:
        batch_op.add_column(sa.Column("next_step", sa.Text(), nullable=True))


def downgrade() -> None:
    raise NotImplementedError("Migrations are forward-only.")
