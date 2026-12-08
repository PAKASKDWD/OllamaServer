package com.spring.app.recipes.domain;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
public class RecipeDto {
	private String rcp_seq;   // 일련번호
	private String rcp_nm;    // 메뉴명(요리명)
	private String rcp_way2;  // 조리방법
	private String rcp_pat2;  // 요리종류
	private String info_wgt;  // 중량(1인분)
	private String info_eng;  // 열량
	private String info_car;  // 탄수화물
	private String info_pro;  // 단백질
	private String info_fat;  // 지방
	private String info_na;   // 나트륨
	private String hash_tag;  // 해쉬태그
	private String att_file_no_main; // 이미지경로(소)
	private String att_file_no_mk;   // 이미지경로(대)
	private String rcp_parts_dtls;   // 재료정보
	private String rcp_na_tip;       // 저감 조리법 TIP 
	
	private String manual01;      // 만드는법_01
	private String manual_img01;  // 만드는법_이미지_01
	private String manual02;      // 만드는법_02
	private String manual_img02;  // 만드는법_이미지_02
	private String manual03;      // 만드는법_03
	private String manual_img03;  // 만드는법_이미지_03
	private String manual04;      // 만드는법_04
	private String manual_img04;  // 만드는법_이미지_04
	private String manual05;      // 만드는법_05
	private String manual_img05;  // 만드는법_이미지_05
	private String manual06;      // 만드는법_06
	private String manual_img06;  // 만드는법_이미지_06
	private String manual07;      // 만드는법_07
	private String manual_img07;  // 만드는법_이미지_07
	private String manual08;      // 만드는법_08
	private String manual_img08;  // 만드는법_이미지_08
	private String manual09;      // 만드는법_09
	private String manual_img09;  // 만드는법_이미지_09
	private String manual10;      // 만드는법_10
	private String manual_img10;  // 만드는법_이미지_10
	private String manual11;      // 만드는법_11
	private String manual_img11;  // 만드는법_이미지_11
	private String manual12;      // 만드는법_12
	private String manual_img12;  // 만드는법_이미지_12
	private String manual13;      // 만드는법_13
	private String manual_img13;  // 만드는법_이미지_13
	private String manual14;      // 만드는법_14
	private String manual_img14;  // 만드는법_이미지_14
	private String manual15;      // 만드는법_15
	private String manual_img15;  // 만드는법_이미지_15
	private String manual16;      // 만드는법_16
	private String manual_img16;  // 만드는법_이미지_16
	private String manual17;      // 만드는법_17
	private String manual_img17;  // 만드는법_이미지_17
	private String manual18;      // 만드는법_18
	private String manual_img18;  // 만드는법_이미지_18
	private String manual19;      // 만드는법_19
	private String manual_img19;  // 만드는법_이미지_19
	private String manual20;      // 만드는법_20
	private String manual_img20;  // 만드는법_이미지_20

	private String embedding_text;
	private String embedding;
}
