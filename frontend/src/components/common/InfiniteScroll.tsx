import React, { CSSProperties, ReactNode } from "react"

const defaultFetchMargin = 1024;

export type InfiniteScrollProps = {
  style?: CSSProperties
  className?: string
  fetchContent?: () => any
  fetchMargin?: number
  children: ReactNode
}

const InfiniteScroll = React.forwardRef<HTMLDivElement,InfiniteScrollProps>((props, ref) => {

  const fetchMargin = props.fetchMargin !== undefined ? props.fetchMargin : defaultFetchMargin;

  const onScroll = (e: React.UIEvent<HTMLDivElement, UIEvent>) => {

    const { scrollTop, clientHeight, scrollHeight } = e.currentTarget
    const withinFetchMargin = scrollHeight - (scrollTop + clientHeight) <= fetchMargin

    if (withinFetchMargin && props.fetchContent)
      props.fetchContent()
  }

  return (
    <div style={ props.style } className={props.className} ref = {ref} onScroll = { onScroll }>
      { props.children }
    </div>
  );
})

export default InfiniteScroll
