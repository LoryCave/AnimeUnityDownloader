package com.deepcave.audw.models;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import lombok.Getter;
import lombok.Setter;

@Getter @Setter
@JsonIgnoreProperties(ignoreUnknown = true)
public class Record {
    private Integer id;
    private String title;
    private ImagesData images;
    private String plot;
    private Integer year;
    private Integer total_episodes;
    private String type;
    private String title_ja;
    private String title_it;
    private String slug;
}
