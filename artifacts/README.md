# Managed launchers

These folders retain the registered preview metadata and generated production outputs. They are not the application source folders.

| Managed application | Source |
| --- | --- |
| `purr-and-pour` | `frontend/cafe` |
| `api-server` | `backend/auth-gateway` and `backend/coffee-api` |
| `mockup-sandbox` | `design/canvas` |

Managed commands resolve the unchanged workspace package names. Do not move the registered metadata or edit generated `dist` files.

The Canvas `src` and `public` symlinks preserve existing saved component references; their real files are under `design/canvas`.
