import type { AgentConfigView } from "../sdk";
import { SparklesIcon } from "./icons";

type Props = {
    agent?: AgentConfigView | null;
    iconClassName?: string;
};

export default function AgentAvatar({agent, iconClassName = "h-3 w-3"}: Props) {
    const avatar = agent?.avatar?.trim() ?? "";
    if (avatar && /^(https?:\/\/|data:image\/|\/)/i.test(avatar)) {
        return (
            <img
                src={avatar}
                alt=""
                className="h-full w-full rounded-[inherit] object-cover"
            />
        );
    }
    if (avatar) {
        return (
            <span className="flex h-full w-full items-center justify-center overflow-hidden rounded-[inherit] leading-none">
                {avatar}
            </span>
        );
    }
    return <SparklesIcon className={iconClassName}/>;
}
