# Wisemapping API Documentation

Welcome to the Wisemapping REST API documentation. This API provides comprehensive functionality for managing mind maps, users, collaboration, and administrative tasks.

## Table of Contents

- [Getting Started](#getting-started)
- [Authentication](#authentication)
- [Base URL](#base-url)
- [API Endpoints](#api-endpoints)
- [Data Models](#data-models)
- [Error Handling](#error-handling)
- [Rate Limiting](#rate-limiting)
- [Examples](#examples)
- [SDKs and Tools](#sdks-and-tools)

## Getting Started

The Wisemapping API is a RESTful service that allows you to:

- Create, read, update, and delete mind maps
- Manage user accounts and authentication
- Handle collaboration and sharing
- Organize content with labels
- Perform administrative tasks (admin users only)

### Prerequisites

- A Wisemapping account
- Basic understanding of REST APIs
- Knowledge of JSON and HTTP

## Authentication

The API uses JWT (JSON Web Token) authentication. Here's how to authenticate:

### 1. Get Authentication Token

```bash
curl -X POST "https://your-domain.com/api/restful/authenticate" \
  -H "Content-Type: application/json" \
  -d '{
    "email": "your-email@example.com",
    "password": "your-password"
  }'
```

**Response:**
```
eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9...
```

### 2. Use Token in Requests

Include the token in the Authorization header:

```bash
curl -X GET "https://your-domain.com/api/restful/account" \
  -H "Authorization: Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9..."
```

### 3. Token Expiration

JWT tokens have an expiration time (typically 7 days). When a token expires, you'll receive a 401 Unauthorized response. Re-authenticate to get a new token.

## Base URL

The API base URL format is:
```
https://your-domain.com/api/restful
```

For development:
```
http://localhost:8080/api/restful
```

## API Endpoints

### Authentication

| Method | Endpoint | Description | Auth Required |
|--------|----------|-------------|---------------|
| POST | `/authenticate` | Authenticate user and get JWT token | No |
| POST | `/logout` | Logout user and invalidate token | Yes |

### Account Management

| Method | Endpoint | Description | Auth Required |
|--------|----------|-------------|---------------|
| GET | `/account` | Get current user account info | Yes |
| PUT | `/account/password` | Change user password | Yes |
| PUT | `/account/firstname` | Update first name | Yes |
| PUT | `/account/lastname` | Update last name | Yes |
| PUT | `/account/locale` | Update locale preference | Yes |
| DELETE | `/account` | Delete user account | Yes |

### User Registration

| Method | Endpoint | Description | Auth Required |
|--------|----------|-------------|---------------|
| POST | `/users` | Register new user | No |
| PUT | `/users/resetPassword` | Reset user password | No |

### Mindmap Management

| Method | Endpoint | Description | Auth Required |
|--------|----------|-------------|---------------|
| GET | `/maps` | Get user's mindmaps | Yes |
| POST | `/maps` | Create new mindmap | Yes |
| GET | `/maps/{id}` | Get mindmap details. `creator` and `owner` (emails) are `null` for whoever the map is not shared with | Yes |
| PUT | `/maps/{id}` | Update mindmap properties | Yes |
| DELETE | `/maps/{id}` | Delete mindmap | Yes |
| GET | `/maps/legacy/{number}` | Get the `id` of a map from the number in an old link | No* |
| GET | `/maps/{id}/metadata` | Get mindmap metadata. `createdBy` (email) is `null` for whoever the map is not shared with; `creatorFullName` is always there | No* |
| PUT | `/maps/{id}/document` | Update mindmap document | Yes |
| GET | `/maps/{id}/document/xml` | Get mindmap XML | Yes |
| GET | `/maps/{id}/document/preview` | Get the mindmap XML with only what a small preview draws: the same format, without notes, links, icons, tasks and images, and with the central topic and two levels under it. `204 No Content` when it has no preview: more than 200 topics are left, or it can not be read | No* |
| PUT | `/maps/{id}/document/xml` | Update mindmap XML | Yes |
| PUT | `/maps/{id}/title` | Update mindmap title | Yes |
| PUT | `/maps/{id}/description` | Update mindmap description | Yes |
| PUT | `/maps/{id}/publish` | Update publish status | Yes |
| GET | `/maps/{id}/starred` | Get starred status | Yes |
| PUT | `/maps/{id}/starred` | Update starred status | Yes |
| GET | `/maps/{id}/history` | Get mindmap history. `403 Forbidden` for whoever the map is not shared with, also when it is public | Yes |
| POST | `/maps/{id}/history/{hid}` | Revert to history version | Yes |
| GET | `/maps/{id}/{hid}/document/xml` | Get XML from history. `403 Forbidden` for whoever the map is not shared with, also when it is public | Yes |
| POST | `/maps/{id}` | Duplicate mindmap | Yes |
| DELETE | `/maps/batch` | Delete multiple mindmaps | Yes |
| POST | `/maps/validate-note` | Validate note content | Yes |

*No authentication required for public mindmaps

The `{id}` of a map, here, in the live room and in the `id` and `ResourceId` of the answers, is its hash: 32 hexadecimal digits, made at random when the map is created. The number the map has in the database is not accepted. Maps created before the hash have links with that number: `GET /maps/legacy/{number}` answers `{"id": "<hash>"}` for one the caller can see, and `403` for any other, the number of a newer map included.

One account edits a map at a time. An endpoint that writes the content of a map (`PUT /maps/{id}/document`, `PUT /maps/{id}/document/xml`, `PUT /maps/{id}` with `xml`, `POST /maps/{id}/history/{hid}`) answers `409 Conflict` while somebody else is editing it. If nobody is, the save makes the caller the editor for two minutes.

`GET /maps/{id}/document/xml` and `PUT /maps/{id}/document` answer with the version of the content in the `X-Map-Version` header (`version` in `GET /maps/{id}/metadata?xml=true`). Send it back in the same header of `PUT /maps/{id}/document`: the save is refused with `409 Conflict` if the map changed after that version, whoever did it, unless the map already has exactly the content that is sent. Read the map again, and save on top of it. Without it nothing is checked. The `base` query parameter does the same, for older clients. While several people edit the map (see the live room below) the API keeps it: this `PUT` is refused with `409 Conflict`, and `GET /maps/{id}/document/xml` has the last change of the map it returns in the `X-Map-Sequence: <epoch>:<seq>` header.

The previous version goes to the history of the map before a save when its last entry is more than 10 minutes old, when the map had not changed for 10 minutes, when the save has `minor=false`, or when an old version takes its place.

A map has at most 4,000 topics, and 500 levels when several people edit it. Each note has at most 10,000 characters by default and fewer than 10 links.

#### Live room of a map (STOMP)

The people who have a map open share a room over STOMP on the WebSocket `/api/ws` (no SockJS). The `CONNECT` frame carries the session token in an `Authorization: Bearer <token>` header. Only collaborators of the map can join; a public map does not open its room to visitors.

| Frame | Destination | Purpose |
|-------|-------------|---------|
| SUBSCRIBE | `/topic/maps/{id}` | What happens on the map, by `type`: see the next table |
| SUBSCRIBE | `/topic/maps/{id}/actions` | Each accepted change: `{"copy", "number", "epoch", "seq", "action"}`. One that was not accepted: `{"copy", "number", "rejected": true, "reason"}`. `reason` is `locked` (somebody works on that), `permission`, `rate` (too many in a second), `size` (the map would have too many topics or levels) or `content` (not valid, or not allowed in a map); there may be others |
| SUBSCRIBE | `/topic/maps/{id}/activity` | What each one is doing: selected topics, text being typed |
| SUBSCRIBE | `/topic/maps/{id}/cursors` | Cursor positions, in map coordinates |
| SUBSCRIBE | `/app/maps/{id}/room` | Join. Replies once: see below. Subscribe to the topics before it, so that nothing is missed |
| SEND | `/app/maps/{id}/action` | A change: `{"copy": "c1", "number": 7, "epoch": 3, "action": {...}}`. Only while the map is live |
| SEND | `/app/maps/{id}/lock` | Works on some topics: `{"request": 4, "kind": "TEXT", "topics": [3], "target": null}`. `kind` is `TEXT`, `NOTE`, `LINK` or `DRAG`; `target` is where they are dragged to. Without `kind`, on none. Send it again at least every 90 s while it lasts |
| SEND | `/app/maps/{id}/activity` | `{"topics": [3], "editing": 3, "text": "Dra"}`, with nulls when nothing is typed |
| SEND | `/app/maps/{id}/cursor` | The caller's cursor: `{"x": 10, "y": 20}`, or nulls when it is off the map |
| SEND | `/app/maps/{id}/claim` | Become the editor, when only one can edit, nobody does and the caller has the editor role |
| SEND | `/app/maps/{id}/leave` | Leave the room |

| `type` | Purpose |
|--------|---------|
| `presence` | Who is there. `shared` tells that everybody who can edit does. Otherwise one person does, the one with `editing` |
| `live` | The API keeps the map from now on: `epoch`, `seq`, and the `version` in the database it starts from |
| `live-ended` | It does not any more. Everything up to `seq` is saved as `version` |
| `saved` | The database has the map up to `seq`, as `version`. `epoch` is 0 when a browser saved it |
| `locks` | Everything being worked on, by whom, and the `refused` request, if any |

**Joining.** The `SUBSCRIBE` to the room takes these headers: `shares: true` (the page can edit along with others; without it one person edits at a time), `copy` (a name for this open copy of the map, up to 40 letters, digits and dashes) and, after a cut, `position: <epoch>:<seq>` (the last change it has). The reply has the caller's `personId` and `cursorId`, the `presence`, the `version` of the map in the database and, for the ids of new topics, `idSlot` and `idSlots`: the ids given by a tab leave the rest `idSlot` when divided by `idSlots`. While the map is live, `live` has its `epoch`, `seq` and `savedSeq`, the last number `accepted` of the copy, the `locks`, and the `actions` the copy lacks; when they are null, download the map.

**Order.** `seq` grows by one with each accepted change, and starts again with each `epoch`. Play the changes in that order, the own ones included. With one missing, or in another epoch, download the map: `X-Map-Sequence` tells where to go on from. A change sent with an old `epoch`, or when the map is not live any more, is dropped: send it again. Any other gets an answer; one sent again gets the same answer as the first time.

A map is live while two or more tabs with `shares: true` have it open and somebody can edit it. Only collaborators with the editor role change it; the API checks each change. Presence and locks carry a growing `version`: ignore one older than the last received. A message over 512 KB closes the connection, and a tab that sends more than 300 changes in a second has the rest rejected.

**When the API ends the connection.** After a STOMP `ERROR` frame do not connect again: the caller may not be there, because the map was deleted or is not shared with them, the account was suspended, or the browser sends too much. After any other end, such as when the database did not answer, connect and join again.

Maps and rooms live in the memory of the API, so they need a single API instance.

### Collaboration

| Method | Endpoint | Description | Auth Required |
|--------|----------|-------------|---------------|
| GET | `/maps/{id}/collabs` | Get mindmap collaborators, with their emails. `403 Forbidden` for whoever the map is not shared with, also when it is public | Yes |
| POST | `/maps/{id}/collabs` | Add collaborators. Each one new, or whose role changes, gets an email; `429 Too Many Requests`, with nothing changed, past the invitations an account may send (`collaborationInviteLimiter`, 100 an hour) | Yes |
| PUT | `/maps/{id}/collabs` | Update collaborators. Same emails and limit as `POST` | Yes |
| DELETE | `/maps/{id}/collabs` | Remove collaborator | Yes |

### Labels

| Method | Endpoint | Description | Auth Required |
|--------|----------|-------------|---------------|
| GET | `/labels` | Get user labels | Yes |
| POST | `/labels` | Create new label | Yes |
| DELETE | `/labels/{id}` | Delete label | Yes |
| POST | `/maps/{id}/labels` | Add label to mindmap | Yes |
| DELETE | `/maps/{id}/labels/{lid}` | Remove label from mindmap | Yes |

### Admin (Admin Users Only)

| Method | Endpoint | Description | Auth Required |
|--------|----------|-------------|---------------|
| GET | `/admin/users` | Get all users | Admin |
| POST | `/admin/users` | Create user | Admin |
| GET | `/admin/users/{id}` | Get user by ID | Admin |
| PUT | `/admin/users/{id}` | Update user | Admin |
| DELETE | `/admin/users/{id}` | Delete user | Admin |
| GET | `/admin/users/email/{email}` | Get user by email | Admin |
| PUT | `/admin/users/{id}/password` | Change user password | Admin |
| GET | `/admin/maps` | Get all mindmaps | Admin |
| GET | `/admin/maps/{id}` | Get mindmap by ID | Admin |
| PUT | `/admin/maps/{id}` | Update mindmap | Admin |
| DELETE | `/admin/maps/{id}` | Delete mindmap | Admin |
| GET | `/admin/maps/{id}/xml` | Get mindmap XML | Admin |
| PUT | `/admin/maps/{id}/spam` | Update spam status | Admin |
| GET | `/admin/system/info` | Get system information | Admin |
| GET | `/admin/system/health` | Get system health | Admin |
| GET | `/admin/jobs` | Get the scheduled jobs, with their next and last runs | Admin |
| GET | `/admin/jobs/runs` | Get the runs of the jobs (`jobId`, `page`, `pageSize`) | Admin |
| POST | `/admin/jobs/{id}/runs` | Start a job now | Admin |

### Configuration

| Method | Endpoint | Description | Auth Required |
|--------|----------|-------------|---------------|
| GET | `/app/config` | Get app configuration | No |

## Data Models

### User

```json
{
  "id": 123,
  "email": "user@example.com",
  "firstname": "John",
  "lastname": "Doe",
  "locale": "en",
  "authenticationType": "DATABASE",
  "admin": false,
  "allowSendEmail": true,
  "creationDate": "2023-01-01T00:00:00Z",
  "suspended": false,
  "active": true
}
```

### Mindmap

```json
{
  "id": 456,
  "title": "My Mind Map",
  "description": "A sample mind map",
  "creator": "user@example.com",
  "creationTime": "2023-01-01T00:00:00Z",
  "lastModificationTime": "2023-01-02T00:00:00Z",
  "lastEditor": "user@example.com",
  "isPublic": false,
  "starred": false,
  "properties": "{\"theme\":\"default\"}",
  "xml": "<map>...</map>"
}
```

### Collaboration

```json
{
  "email": "collaborator@example.com",
  "role": "EDITOR"
}
```

### Label

```json
{
  "id": 789,
  "title": "Important",
  "color": "#ff0000"
}
```

## Error Handling

The API uses standard HTTP status codes and returns detailed error information in JSON format.

### Common Status Codes

- `200 OK` - Request successful
- `201 Created` - Resource created successfully
- `204 No Content` - Request successful, no content returned
- `400 Bad Request` - Invalid request data
- `401 Unauthorized` - Authentication required or invalid
- `403 Forbidden` - Access denied (e.g., admin required)
- `404 Not Found` - Resource not found
- `500 Internal Server Error` - Server error

### Error Response Format

```json
{
  "message": "Error description",
  "code": "ERROR_CODE",
  "details": {
    "field": "Additional error details"
  }
}
```

### Common Error Scenarios

1. **Invalid Authentication**
   ```json
   {
     "message": "Authentication failed",
     "code": "AUTH_FAILED"
   }
   ```

2. **Resource Not Found**
   ```json
   {
     "message": "Map could not be found. Id: 123",
     "code": "MAP_NOT_FOUND"
   }
   ```

3. **Validation Error**
   ```json
   {
     "message": "Validation failed",
     "code": "VALIDATION_ERROR",
     "details": {
       "title": "Title is required"
     }
   }
   ```

## Rate Limiting

API requests are rate limited to prevent abuse. Rate limit information is included in response headers:

- `X-RateLimit-Limit` - Maximum requests per time window
- `X-RateLimit-Remaining` - Remaining requests in current window
- `X-RateLimit-Reset` - Time when the rate limit resets

When rate limited, you'll receive a `429 Too Many Requests` response.

## Examples

### Complete Workflow: Create and Share a Mindmap

#### 1. Authenticate

```bash
curl -X POST "https://your-domain.com/api/restful/authenticate" \
  -H "Content-Type: application/json" \
  -d '{
    "email": "user@example.com",
    "password": "password123"
  }'
```

#### 2. Create a Mindmap

```bash
curl -X POST "https://your-domain.com/api/restful/maps?title=My%20New%20Map" \
  -H "Authorization: Bearer YOUR_JWT_TOKEN" \
  -H "Content-Type: application/xml" \
  -d '<?xml version="1.0" encoding="UTF-8"?>
<map>
  <topic text="Central Topic">
    <topic text="Branch 1"/>
    <topic text="Branch 2"/>
  </topic>
</map>'
```

#### 3. Add Collaborators

```bash
curl -X POST "https://your-domain.com/api/restful/maps/123/collabs" \
  -H "Authorization: Bearer YOUR_JWT_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{
    "collaborations": [
      {
        "email": "collaborator@example.com",
        "role": "EDITOR"
      }
    ],
    "message": "Please help me with this mindmap"
  }'
```

#### 4. Make the Mindmap Public

```bash
curl -X PUT "https://your-domain.com/api/restful/maps/123/publish" \
  -H "Authorization: Bearer YOUR_JWT_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{
    "isPublic": true
  }'
```

### Working with Labels

#### 1. Create a Label

```bash
curl -X POST "https://your-domain.com/api/restful/labels" \
  -H "Authorization: Bearer YOUR_JWT_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{
    "title": "Important",
    "color": "#ff0000"
  }'
```

#### 2. Add Label to Mindmap

```bash
curl -X POST "https://your-domain.com/api/restful/maps/123/labels" \
  -H "Authorization: Bearer YOUR_JWT_TOKEN" \
  -H "Content-Type: application/json" \
  -d '456'
```

### Admin Operations

#### 1. Get All Users

```bash
curl -X GET "https://your-domain.com/api/restful/admin/users?page=0&pageSize=10" \
  -H "Authorization: Bearer ADMIN_JWT_TOKEN"
```

#### 2. Get System Health

```bash
curl -X GET "https://your-domain.com/api/restful/admin/system/health" \
  -H "Authorization: Bearer ADMIN_JWT_TOKEN"
```

## SDKs and Tools

### cURL Examples

All examples in this documentation use cURL, which is available on most systems.

### Postman Collection

You can import the API endpoints into Postman for testing:

1. Download the OpenAPI specification
2. Import into Postman
3. Set up environment variables for base URL and authentication token

### JavaScript/Node.js

```javascript
const axios = require('axios');

class WisemappingAPI {
  constructor(baseUrl) {
    this.baseUrl = baseUrl;
    this.token = null;
  }

  async authenticate(email, password) {
    const response = await axios.post(`${this.baseUrl}/authenticate`, {
      email,
      password
    });
    this.token = response.data;
    return this.token;
  }

  async getAccount() {
    const response = await axios.get(`${this.baseUrl}/account`, {
      headers: { Authorization: `Bearer ${this.token}` }
    });
    return response.data;
  }

  async createMindmap(title, xml) {
    const response = await axios.post(`${this.baseUrl}/maps?title=${encodeURIComponent(title)}`, xml, {
      headers: {
        Authorization: `Bearer ${this.token}`,
        'Content-Type': 'application/xml'
      }
    });
    return response.headers.location;
  }
}

// Usage
const api = new WisemappingAPI('https://your-domain.com/api/restful');
await api.authenticate('user@example.com', 'password123');
const account = await api.getAccount();
console.log(account);
```

### Python

```python
import requests
import json

class WisemappingAPI:
    def __init__(self, base_url):
        self.base_url = base_url
        self.token = None

    def authenticate(self, email, password):
        response = requests.post(f"{self.base_url}/authenticate", json={
            "email": email,
            "password": password
        })
        self.token = response.text
        return self.token

    def get_account(self):
        headers = {"Authorization": f"Bearer {self.token}"}
        response = requests.get(f"{self.base_url}/account", headers=headers)
        return response.json()

    def create_mindmap(self, title, xml):
        headers = {
            "Authorization": f"Bearer {self.token}",
            "Content-Type": "application/xml"
        }
        response = requests.post(
            f"{self.base_url}/maps?title={title}",
            data=xml,
            headers=headers
        )
        return response.headers.get('Location')

# Usage
api = WisemappingAPI('https://your-domain.com/api/restful')
api.authenticate('user@example.com', 'password123')
account = api.get_account()
print(account)
```

## Related Documentation

- **[Backend Documentation](backend/README.md)** - Backend-specific documentation including telemetry and OpenAPI specs
- **[REST Services](backend/rest-api/REST%20Services.md)** - Legacy REST services documentation with CURL examples
- **[Telemetry & Metrics](backend/telemetry/Telemetry.md)** - OpenTelemetry implementation and monitoring
- **[OpenAPI Specifications](backend/openapi-specs/)** - Complete API specifications in OpenAPI format

## Support

For API support and questions:

- **GitHub Issues**: [https://github.com/wisemapping/wisemapping-open-source/issues](https://github.com/wisemapping/wisemapping-open-source/issues)
- **Documentation**: [https://github.com/wisemapping/wisemapping-open-source](https://github.com/wisemapping/wisemapping-open-source)
- **Email**: support@wisemapping.com

## License

This API is licensed under the WiseMapping Public License. See the [LICENSE](https://github.com/wisemapping/wisemapping-open-source/blob/main/LICENSE.md) file for details.
