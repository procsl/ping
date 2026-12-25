import { createRoot } from "react-dom/client";
import AgentApp from "./app/AgentApp";
import { AppThemeProvider } from "./app/theme/ThemeProvider";
import "./styles.css";

createRoot(document.getElementById("root")!).render(
    <AppThemeProvider>
        <AgentApp />
    </AppThemeProvider>,
);
