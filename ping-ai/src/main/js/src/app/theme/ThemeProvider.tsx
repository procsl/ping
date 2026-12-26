import {createContext, useContext, useEffect, useState} from "react";
import type {ReactNode} from "react";
import {ThemeProvider as NextThemeProvider, useTheme} from "next-themes";
import {
    MODE_STORAGE_KEY,
    PALETTE_STORAGE_KEY,
    isPaletteId,
    readStoredPalette,
    type PaletteId,
} from "./palettes";

type PaletteContextValue = {
    palette: PaletteId;
    setPalette: (palette: PaletteId) => void;
};

const PaletteContext = createContext<PaletteContextValue | null>(null);

export function AppThemeProvider({children}: {children: ReactNode}) {
    return (
        <NextThemeProvider
            attribute="class"
            defaultTheme="system"
            enableSystem
            storageKey={MODE_STORAGE_KEY}
            disableTransitionOnChange
        >
            <PaletteProvider>{children}</PaletteProvider>
        </NextThemeProvider>
    );
}

function PaletteProvider({children}: {children: ReactNode}) {
    const [palette, setPaletteState] = useState<PaletteId>(readStoredPalette);
    const {resolvedTheme} = useTheme();

    useEffect(() => {
        document.documentElement.setAttribute("data-theme", palette);
        try {
            localStorage.setItem(PALETTE_STORAGE_KEY, palette);
        } catch {
            // 存储不可用时仅保持当前会话生效
        }
    }, [palette]);

    useEffect(() => {
        const onStorage = (event: StorageEvent) => {
            if (event.key !== PALETTE_STORAGE_KEY) {
                return;
            }
            if (isPaletteId(event.newValue)) {
                setPaletteState(event.newValue);
            }
        };
        window.addEventListener("storage", onStorage);
        return () => window.removeEventListener("storage", onStorage);
    }, []);

    useEffect(() => {
        const timer = window.setTimeout(() => {
            const color = getComputedStyle(document.documentElement)
                .getPropertyValue("--bg-deep").trim();
            const meta = document.querySelector<HTMLMetaElement>('meta[name="theme-color"]');
            if (meta && color) {
                meta.content = color;
            }
        }, 0);
        return () => window.clearTimeout(timer);
    }, [palette, resolvedTheme]);

    const setPalette = (next: PaletteId) => {
        setPaletteState(next);
    };

    return (
        <PaletteContext.Provider value={{palette, setPalette}}>
            {children}
        </PaletteContext.Provider>
    );
}

export function usePalette(): PaletteContextValue {
    const value = useContext(PaletteContext);
    if (!value) {
        throw new Error("usePalette must be used within AppThemeProvider");
    }
    return value;
}

export function useOptionalPalette(): Pick<PaletteContextValue, "palette"> & {
    setPalette?: PaletteContextValue["setPalette"];
} {
    const value = useContext(PaletteContext);
    return {
        palette: value?.palette ?? "default",
        setPalette: value?.setPalette,
    };
}
