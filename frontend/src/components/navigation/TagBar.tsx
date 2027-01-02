import React, {useEffect, useState} from "react";
import {useLocation, useNavigate} from "react-router-dom";
import {buildUrl, copyParams} from "../../api/Util";
import {parseTagsParam} from "../../api/Constants";
import './TagBar.scss';

const TagBar = (props: { tags: Array<string>, total: number }) => {

  const location = useLocation();
  const navigate = useNavigate();

  const [selectedTags, setSelectedTags] = useState<Array<string>>([])

  useEffect(() => {
    const params = new URLSearchParams(location.search)
    setSelectedTags(parseTagsParam(params.get("tag") || ""))
  }, [location]);

  const toggleTag = (tag: string, event: React.MouseEvent) => {
    const params = new URLSearchParams(location.search)
    const newParams = copyParams(params)
    newParams.delete("untagged")

    const nextTags = (event.metaKey || event.shiftKey)
      ? (selectedTags.includes(tag) ? selectedTags.filter(t => t !== tag) : [...selectedTags, tag])
      : (selectedTags.length === 1 && selectedTags[0] === tag ? [] : [tag])

    if (nextTags.length > 0)
      newParams.set("tag", nextTags.join(","))
    else
      newParams.delete("tag")

    navigate(buildUrl("/search", newParams));
  };

  return (
    <div className="tag-bar">
      <div key="tags" className="tags">
        {
          props.tags.map(tag => {
            const className = selectedTags.includes(tag) ? "tag selected-tag" : "tag"

            return (
              <div key={`tag-${tag}`} className={className} onClick={(e) => toggleTag(tag, e)}>
                {tag}
              </div>
            )
          })
        }
      </div>
      <div key="total" className="tag-bar-total"> results: { props.total }</div>
    </div>);
}

export default TagBar
