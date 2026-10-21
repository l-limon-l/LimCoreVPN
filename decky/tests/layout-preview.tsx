import { createRoot } from "react-dom/client";
import createPlugin from "../src/index";

createRoot(document.getElementById("plugin")!).render(createPlugin().content);
