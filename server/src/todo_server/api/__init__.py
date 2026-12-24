"""JSON API routers."""

from todo_server.api.system import router as system_router
from todo_server.api.tasks import router as tasks_router

__all__ = ["system_router", "tasks_router"]
