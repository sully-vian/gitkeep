---
title: no
tags: [yes, 2026, todo]
created: 2026-11-16
---

A header written by hand without quotes.

YAML parsers reinterpret unquoted values: `no` and `yes` can become booleans, `2026` a number and `2026-11-16` a date.
The app never reads it: it must keep it exactly as written, unquoted values included.
