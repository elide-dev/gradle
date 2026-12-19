import { mkdirSync, writeFileSync } from "node:fs";

export default ({ task }) => {
  task("prepare", { description: "Create the output directory" }, () => {
    mkdirSync("build", { recursive: true });
  });
  task("greet", { dependsOn: ["prepare"] }, () => {
    writeFileSync("build/message.txt", "Hello from Elide!\n");
  });
};
