import { ComponentProps } from "react";
import { MdKeyboardArrowDown } from "react-icons/md";
import "./FormField.scss";

export type SelectProps = Omit<ComponentProps<"select">, "size"> & {
  size?: "default" | "compact";
  invalid?: boolean;
  fullWidth?: boolean;
};

const Select = ({
  size = "default",
  invalid = false,
  fullWidth = false,
  className,
  ...props
}: SelectProps) => {
  const wrapperClasses = [
    "select-field-wrapper",
    fullWidth && "select-field-wrapper--full-width",
    className,
  ]
    .filter(Boolean)
    .join(" ");

  const selectClasses = [
    "select-field",
    size === "compact" && "select-field--compact",
    invalid && "select-field--invalid",
  ]
    .filter(Boolean)
    .join(" ");

  return (
    <span className={wrapperClasses}>
      <select className={selectClasses} {...props} />
      <span className="select-field-chevron" aria-hidden="true">
        <MdKeyboardArrowDown size={18} />
      </span>
    </span>
  );
};

export default Select;
