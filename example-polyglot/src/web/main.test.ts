import { test } from "node:test";
import { strictEqual } from "node:assert";
import { double } from "./main.ts";

test("double", () => strictEqual(double(21), 42));
