---
title: "Unknown keys and a horizontal rule"
tags: ["tests"]
aliases: ["extra-keys", "hr test"]
# A comment written by hand in the header
status: "draft"
---

The header has keys an app might not know (`aliases`, `status`) and a comment.
The app never reads it: saving this note must keep it as it is.

The body also contains `---` lines, which a tool reading the header must not mistake for its end:

---

Text after a horizontal rule.

---
