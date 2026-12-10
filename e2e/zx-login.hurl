GET https://{{host}}/zx/auth/supported
HTTP 200
[Asserts]
jsonpath "$.authMethods" contains "password"

POST https://{{host}}/zx/auth/v3/login
{"auth_method":"password","user":"user@{{domain}}","password":"assext"}
HTTP 200
[Asserts]
cookie "ZX_AUTH_TOKEN" exists
cookie "ZM_AUTH_TOKEN" exists

POST https://{{host}}/zx/auth/v3/login
{"auth_method":"password","user":"user@{{domain}}","password":"wrong"}
HTTP 401
